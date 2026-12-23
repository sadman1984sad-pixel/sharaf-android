package sy.sharaf.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupCryptoTest {
    @Test fun passwordProtectedBackupRoundTripsAndRejectsWrongPassword() {
        val original = """{"format":"SHARAF_BACKUP","schemaVersion":1,"customers":[{"name":"عميل","phone":"0994231244"}]}"""
        val encrypted = BackupCrypto.encrypt(original, "Sharaf-Backup-2026")
        assertTrue(encrypted.contains("SHARAF_ENCRYPTED_BACKUP"))
        assertEquals(original, BackupCrypto.decrypt(encrypted, "Sharaf-Backup-2026"))
        val rejected = runCatching { BackupCrypto.decrypt(encrypted, "Wrong-Password") }.isFailure
        assertTrue(rejected)
    }
}
