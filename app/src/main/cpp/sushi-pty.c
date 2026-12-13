#include <jni.h>
#include <pty.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <fcntl.h>
#include <errno.h>
#include <signal.h>
#include <poll.h>
#include <sys/wait.h>
#include <sys/ioctl.h>
#include <termios.h>
#include <android/log.h>

#define TAG "sushi-pty"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

typedef struct {
    int master_fd;
    pid_t child_pid;
    /* Pipe that ends a blocked nativeRead or nativeWrite: [0] is polled next to master_fd, [1] is written
     * by nativeInterrupt. It is never drained, so every later read or write ends at once as
     * well. */
    int wake_fd[2];
} PtySession;

/*
 * Copy a Java String[] into a NULL-terminated C string array.
 * Each element is strdup'd and the JNI local ref is released in the same
 * iteration to avoid accumulating references (limit ~512).
 */
static char **copy_jstring_array(JNIEnv *env, jobjectArray arr, jsize len) {
    char **out = calloc(len + 1, sizeof(char *));
    if (!out) return NULL;
    for (jsize i = 0; i < len; i++) {
        jstring s = (jstring)(*env)->GetObjectArrayElement(env, arr, i);
        if (s) {
            const char *utf = (*env)->GetStringUTFChars(env, s, NULL);
            if (utf) {
                out[i] = strdup(utf);
                (*env)->ReleaseStringUTFChars(env, s, utf);
            }
            (*env)->DeleteLocalRef(env, s);
        }
    }
    return out;
}

static void free_string_array(char **arr, jsize len) {
    if (!arr) return;
    for (jsize i = 0; i < len; i++) free(arr[i]);
    free(arr);
}

/* Apply KEY=VALUE pairs from envp to the process environment. */
static void apply_env(char **envp, jsize envc) {
    for (jsize i = 0; i < envc; i++) {
        if (!envp[i]) continue;
        char *kv = strdup(envp[i]);
        if (!kv) continue;
        char *eq = strchr(kv, '=');
        if (eq) { *eq = '\0'; setenv(kv, eq + 1, 1); }
        /* intentionally not freed — exec replaces the address space */
    }
}

/*
 * Tear down a PTY child without blocking indefinitely.
 *
 * Closing the master fd first delivers a hangup to the slave side and unblocks any
 * reader. We then send SIGHUP and poll waitpid(WNOHANG) for a short grace period.
 * Interactive shells (sh -i) may ignore SIGHUP and never exit — observed on the
 * API 37 ps16k emulator, where a blocking waitpid(pid, NULL, 0) here hung
 * nativeClose forever and timed out the instrumented tests — so if the child is
 * still alive we escalate to SIGKILL, which cannot be caught or ignored, and reap
 * it. This bounds teardown to roughly the grace window instead of hanging.
 */
static void reap_pty_child(pid_t child_pid, int master_fd) {
    if (master_fd >= 0) close(master_fd);
    kill(child_pid, SIGHUP);

    int reaped = 0;
    for (int i = 0; i < 20; i++) { /* up to ~200 ms */
        pid_t r = waitpid(child_pid, NULL, WNOHANG);
        if (r == child_pid || (r == -1 && errno == ECHILD)) {
            reaped = 1;
            break;
        }
        usleep(10 * 1000); /* 10 ms */
    }

    if (!reaped) {
        kill(child_pid, SIGKILL); /* unignorable — waitpid returns promptly */
        waitpid(child_pid, NULL, 0);
    }
}

JNIEXPORT jlong JNICALL
Java_net_hlan_sushi_LocalShellBackend_nativeStart(
        JNIEnv *env, jclass clazz,
        jstring cmd, jobjectArray argv, jobjectArray envp) {

    /* strdup cmd immediately so the JNI reference can be released at once. */
    const char *cmd_utf = (*env)->GetStringUTFChars(env, cmd, NULL);
    if (!cmd_utf) return 0L;
    char *cmd_str = strdup(cmd_utf);
    (*env)->ReleaseStringUTFChars(env, cmd, cmd_utf);
    if (!cmd_str) return 0L;

    jsize argc = (*env)->GetArrayLength(env, argv);
    jsize envc = (*env)->GetArrayLength(env, envp);

    char **c_argv = copy_jstring_array(env, argv, argc);
    char **c_envp = copy_jstring_array(env, envp, envc);
    if (!c_argv || !c_envp) {
        free_string_array(c_argv, argc);
        free_string_array(c_envp, envc);
        free(cmd_str);
        return 0L;
    }

    int master_fd;
    pid_t child_pid = forkpty(&master_fd, NULL, NULL, NULL);

    if (child_pid < 0) {
        LOGE("forkpty failed: %s", strerror(errno));
        free_string_array(c_argv, argc);
        free_string_array(c_envp, envc);
        free(cmd_str);
        return 0L;
    }

    if (child_pid == 0) {
        /* child: apply env then exec; _exit on failure so atexit is skipped */
        apply_env(c_envp, envc);
        execvp(cmd_str, c_argv);
        _exit(127);
    }

    /* parent: FD_CLOEXEC so master_fd doesn't leak into later forks */
    fcntl(master_fd, F_SETFD, FD_CLOEXEC);
    /* Non-blocking: nativeRead and nativeWrite wait in poll(), next to the wake pipe, so
     * nativeInterrupt ends either of them. */
    int fl = fcntl(master_fd, F_GETFL);
    if (fl >= 0) fcntl(master_fd, F_SETFL, fl | O_NONBLOCK);
    free_string_array(c_argv, argc);
    free_string_array(c_envp, envc);
    free(cmd_str);

    PtySession *sess = malloc(sizeof(PtySession));
    if (!sess) {
        reap_pty_child(child_pid, master_fd);
        return 0L;
    }
    if (pipe(sess->wake_fd) != 0) {
        LOGE("pipe failed: %s", strerror(errno));
        free(sess);
        reap_pty_child(child_pid, master_fd);
        return 0L;
    }
    fcntl(sess->wake_fd[0], F_SETFD, FD_CLOEXEC);
    fcntl(sess->wake_fd[1], F_SETFD, FD_CLOEXEC);
    sess->master_fd = master_fd;
    sess->child_pid = child_pid;
    return (jlong)(uintptr_t)sess;
}

/*
 * Waits until the PTY master is ready for `events` (POLLIN or POLLOUT). Returns 1 when the
 * caller should go on to read() or write() — a hangup or error on the master counts, so
 * that call reports it — and 0 when nativeInterrupt ended the wait or poll() failed.
 */
static int wait_for_pty(PtySession *sess, short events) {
    struct pollfd fds[2];
    fds[0].fd = sess->master_fd;
    fds[0].events = events;
    fds[1].fd = sess->wake_fd[0];
    fds[1].events = POLLIN;
    int ready;
    do {
        fds[0].revents = 0;
        fds[1].revents = 0;
        ready = poll(fds, 2, -1);
    } while (ready < 0 && errno == EINTR);
    return ready >= 0 && fds[1].revents == 0;
}

JNIEXPORT jint JNICALL
Java_net_hlan_sushi_LocalShellBackend_nativeRead(
        JNIEnv *env, jclass clazz, jlong handle, jbyteArray buf) {

    PtySession *sess = (PtySession *)(uintptr_t)handle;

    jsize len = (*env)->GetArrayLength(env, buf);
    jbyte *bytes = (*env)->GetByteArrayElements(env, buf, NULL);
    if (!bytes) return -1;

    /* Wait for PTY output or for nativeInterrupt, whichever comes first. A hangup on the
     * master falls through to read(), which reports it as before. */
    ssize_t n;
    for (;;) {
        if (!wait_for_pty(sess, POLLIN)) {
            n = -1;
            break;
        }
        n = read(sess->master_fd, bytes, (size_t)len);
        if (n < 0 && (errno == EINTR || errno == EAGAIN)) continue;
        break;
    }

    if (n < 0 && errno == EIO) n = -1;

    (*env)->ReleaseByteArrayElements(env, buf, bytes, n > 0 ? 0 : JNI_ABORT);
    return (jint)n;
}

JNIEXPORT jint JNICALL
Java_net_hlan_sushi_LocalShellBackend_nativeWrite(
        JNIEnv *env, jclass clazz, jlong handle, jbyteArray data) {

    PtySession *sess = (PtySession *)(uintptr_t)handle;
    jsize len = (*env)->GetArrayLength(env, data);
    jbyte *bytes = (*env)->GetByteArrayElements(env, data, NULL);
    if (!bytes) return -1;

    /* Each chunk waits until the PTY takes input or nativeInterrupt ends the wait. */
    ssize_t written = 0;
    int interrupted = 0;
    while (written < len) {
        if (!wait_for_pty(sess, POLLOUT)) {
            interrupted = 1;
            break;
        }
        ssize_t n = write(sess->master_fd, bytes + written, (size_t)(len - written));
        if (n < 0 && (errno == EINTR || errno == EAGAIN)) continue;
        if (n <= 0) break;
        written += n;
    }

    (*env)->ReleaseByteArrayElements(env, data, bytes, JNI_ABORT);
    return interrupted ? -1 : (jint)written;
}

JNIEXPORT void JNICALL
Java_net_hlan_sushi_LocalShellBackend_nativeResize(
        JNIEnv *env, jclass clazz, jlong handle,
        jint col, jint row, jint widthPx, jint heightPx) {

    PtySession *sess = (PtySession *)(uintptr_t)handle;
    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_col = (unsigned short)col;
    ws.ws_row = (unsigned short)row;
    ws.ws_xpixel = (unsigned short)widthPx;
    ws.ws_ypixel = (unsigned short)heightPx;
    ioctl(sess->master_fd, TIOCSWINSZ, &ws);
}

/* Ends the nativeRead and nativeWrite in progress on this session, and every later one,
 * with -1. */
JNIEXPORT void JNICALL
Java_net_hlan_sushi_LocalShellBackend_nativeInterrupt(
        JNIEnv *env, jclass clazz, jlong handle) {

    if (handle == 0L) return;
    PtySession *sess = (PtySession *)(uintptr_t)handle;
    const char wake = 1;
    ssize_t n;
    do {
        n = write(sess->wake_fd[1], &wake, 1);
    } while (n < 0 && errno == EINTR);
}

/* Frees the session. The caller makes sure no native call on this handle is running or can
 * start: LocalShellBackend.disconnect calls nativeInterrupt and takes the session's lock
 * exclusively first. */
JNIEXPORT void JNICALL
Java_net_hlan_sushi_LocalShellBackend_nativeClose(
        JNIEnv *env, jclass clazz, jlong handle) {

    if (handle == 0L) return;
    PtySession *sess = (PtySession *)(uintptr_t)handle;
    reap_pty_child(sess->child_pid, sess->master_fd);
    close(sess->wake_fd[0]);
    close(sess->wake_fd[1]);
    free(sess);
}
