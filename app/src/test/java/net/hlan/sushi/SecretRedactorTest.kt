package net.hlan.sushi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fixtures for what must not reach a cloud prompt from the command history: commands whose
 * output is withheld whole, and secret shapes that are replaced in the rest.
 */
class SecretRedactorTest {

    // --- readsSecretSource ---

    @Test
    fun readsSecretSource_matchesSecretBearingCommands() {
        val commands = listOf(
            "env",
            "printenv",
            "printenv DATABASE_URL",
            "sudo env",
            "export -p",
            "export",
            "set",
            "declare -x",
            "cat .env",
            "cat /srv/app/.env.production",
            "less config/prod.env",
            "head -n 5 server.pem",
            "tail /etc/ssl/private/site.key",
            "grep -r PASS ~/.ssh/",
            "sed -n 1,5p ~/.ssh/id_ed25519",
            "cat id_rsa",
            "cat /etc/shadow",
            "sudo cat /etc/shadow",
            "cat ~/.aws/credentials",
            "cat ~/.config/gcloud/application_default_credentials.json",
            "cat my-secrets.yaml",
            "cat /run/secrets/db",
            "cat api_token.txt",
            "kubectl get secret db -o yaml",
            "kubectl get secrets",
            "aws configure list",
            "docker inspect web",
            "docker compose config",
            "cat ~/.netrc",
            "cat ~/.bash_history",
            "history",
            "history | tail -n 20",
            "fc -l",
            "sudo -u alice history",
            "doas -u alice fc -l",
            "sh -c 'sudo -u alice history'",
            "ssh web history",
            "ssh web fc -l",
            "kubectl exec web -- history",
            "cat /proc/1/environ",
            "gh auth token",
            "gcloud auth print-access-token",
            "systemctl show app.service",
            "sudo sh -c 'cat .env'",
            "bash -c \"printenv\"",
            "cd /srv/app && cat .env",
            "uptime; env | sort",
            "echo $(cat .env)",
            "base64 < .env",
            "FOO=1 env",
            "ssh -i ~/.ssh/id_ed25519 backup uptime",
            "/usr/local/bin/aws configure list",
            "/usr/bin/docker inspect web",
            "docker --context prod inspect web",
            "aws --profile prod configure list",
            "cat *.env*",
            "cat /tmp/private_key",
            "cat \"\$PRIVATE_KEY_FILE\"",
            "tar cf - ~/.aws",
            "find ~/.ssh -type f -exec cat {} \\;",
            "sh -c 'set'",
            "bash -c 'export -p'",
            "sudo bash -lc \"declare -x\""
        )

        commands.forEach { command ->
            assertTrue("should withhold output of: $command", SecretRedactor.readsSecretSource(command))
        }
    }

    @Test
    fun readsSecretSource_leavesOrdinaryCommandsAlone() {
        val commands = listOf(
            "kubectl rollout history deployment/web",
            "helm history web",
            "uptime",
            "df -h",
            "free -m",
            "ls -la /var/log",
            "cat /etc/os-release",
            "cat /etc/passwd",
            "tail -n 50 /var/log/syslog",
            "systemctl status nginx",
            "journalctl -u nginx --since today",
            "docker ps",
            "docker --context prod ps",
            "sh -c 'set -e; ./build.sh'",
            "kubectl get pods",
            "set -e",
            "set -euo pipefail && ./build.sh",
            "export PATH=/usr/local/bin:\$PATH",
            "cat ~/keys.txt",
            "cat id_rsa.pub",
            "ip addr",
            "git status",
            "python3 -m venv venv",
            ""
        )

        commands.forEach { command ->
            assertFalse("should not withhold output of: $command", SecretRedactor.readsSecretSource(command))
        }
    }

    // --- redact ---

    @Test
    fun redact_replacesKnownTokenShapes() {
        val secrets = listOf(
            "AKIAIOSFODNN7EXAMPLE",
            "ghp_abcdefghijklmnopqrstuvwxyz0123456789",
            "github_pat_11ABCDEFG0abcdefghijkl_mnopqrstuvwxyz",
            "glpat-abcdefghij0123456789",
            "sk-abcdefghijklmnopqrstuvwxyz012345",
            "sk-ant-api03-abcdefghijklmnopqrstuvwxyz",
            "AIzaSyA1234567890abcdefghijklmnopqrstuv",
            "xoxb-1234567890-abcdefghijkl",
            "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.dozjgNryP4J3jVmNHl0w5N_XgL0n3I9PlFUP0THsR8U"
        )

        secrets.forEach { secret ->
            val redacted = SecretRedactor.redact("before $secret after")
            assertEquals("for $secret", "before ${SecretRedactor.REDACTED} after", redacted)
        }
    }

    @Test
    fun redact_keepsTheNameAndHidesTheValue() {
        assertEquals("DB_PASSWORD=[redacted]", SecretRedactor.redact("DB_PASSWORD=hunter2"))
        assertEquals("password: [redacted]", SecretRedactor.redact("password: hunter2"))
        assertEquals("export API_KEY=[redacted]", SecretRedactor.redact("export API_KEY=\"abc def\""))
        assertEquals(
            "{\"client_secret\": [redacted], \"port\": 8080}",
            SecretRedactor.redact("{\"client_secret\": \"abc123\", \"port\": 8080}")
        )
        assertEquals(
            "{\"client_secret\":[redacted]}",
            SecretRedactor.redact("{\"client_secret\":\"abc\\\"def\"}")
        )
        assertEquals("AWS_SECRET_ACCESS_KEY=[redacted]", SecretRedactor.redact("AWS_SECRET_ACCESS_KEY=wJalrXUtnFEMI/K7MDENG/bPxRfiCY"))
    }

    @Test
    fun redact_hidesCredentialsInUrlsHeadersAndFlags() {
        assertEquals(
            "postgres://app:[redacted]@db.internal:5432/app",
            SecretRedactor.redact("postgres://app:hunter2@db.internal:5432/app")
        )
        assertEquals(
            "curl -H 'Authorization: Bearer [redacted]' https://api.example.test",
            SecretRedactor.redact("curl -H 'Authorization: Bearer abcdef0123456789abcdef' https://api.example.test")
        )
        assertEquals(
            "Authorization: Basic [redacted]",
            SecretRedactor.redact("Authorization: Basic dXNlcjpodW50ZXIy")
        )
        assertEquals("Bearer [redacted]", SecretRedactor.redact("Bearer abcdefghijklmnopqrst"))
        assertEquals("mysql -u root -p[redacted] shop", SecretRedactor.redact("mysql -u root -phunter2 shop"))
        assertEquals("sshpass -p[redacted] ssh pi@host", SecretRedactor.redact("sshpass -phunter2 ssh pi@host"))
        assertEquals("sshpass -p[redacted] ssh pi@host", SecretRedactor.redact("sshpass -p'hunter2' ssh pi@host"))
        assertEquals("sshpass -p [redacted] ssh pi@host", SecretRedactor.redact("sshpass -p hunter2 ssh pi@host"))
        assertEquals("curl -u admin:[redacted] https://x.test", SecretRedactor.redact("curl -u admin:hunter2 https://x.test"))
        assertEquals("deploy --token [redacted] --env prod", SecretRedactor.redact("deploy --token abc123 --env prod"))
        assertEquals("deploy --password=[redacted]", SecretRedactor.redact("deploy --password=abc123"))
    }

    @Test
    fun redact_hidesPemBlocks_evenCutOff() {
        val complete = "key:\n-----BEGIN OPENSSH PRIVATE KEY-----\nb3BlbnNzaC1rZXk\n-----END OPENSSH PRIVATE KEY-----\ndone"
        assertEquals("key:\n[redacted]\ndone", SecretRedactor.redact(complete))

        val cutOff = "-----BEGIN RSA PRIVATE KEY-----\nMIIEpAIBAAKCAQEA…"
        assertEquals("[redacted]", SecretRedactor.redact(cutOff))
    }

    @Test
    fun redact_leavesOrdinaryOutputAlone() {
        val lines = listOf(
            " 14:32:01 up 12 days,  3:04,  1 user,  load average: 0.12, 0.08, 0.05",
            "/dev/sda1        50G   12G   38G  24% /",
            "Active: active (running) since Mon 2026-04-27 09:00:01 UTC; 1 day 5h ago",
            "commit 1478c02a9d1e4f6b8c0d2e4f6a8b0c1d2e3f4a5b",
            "author: Lari",
            "https://github.com/hlan-net/sushi-ssh-client",
            "ssh pi@192.168.1.5 -p 2222",
            "mysql --port 3306 -u root shop",
            "docker run -u 1000:1000 alpine",
            "PWD=/home/pi",
            "Bearer authentication is required",
            "-----BEGIN CERTIFICATE-----"
        )

        lines.forEach { line -> assertEquals(line, SecretRedactor.redact(line)) }
    }

    @Test
    fun redact_isIdempotent() {
        val inputs = listOf(
            "DB_PASSWORD=hunter2",
            "password: hunter2",
            "Authorization: Bearer abcdef0123456789abcdef",
            "postgres://app:hunter2@db/app",
            "deploy --token abc123",
            "mysql -u root -phunter2 shop",
            "curl -u admin:hunter2 https://x.test"
        )

        inputs.forEach { input ->
            val once = SecretRedactor.redact(input)
            assertEquals("for $input", once, SecretRedactor.redact(once))
        }
    }
}
