package com.vastbase.migrator.infra.crypto;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AesGcmCipherTest {

    @TempDir
    Path tempDir;

    private Path keyFile() {
        return tempDir.resolve(".secret.key");
    }

    @Test
    void roundTripRestoresChineseAndSpecialChars() throws Exception {
        AesGcmCipher cipher = new AesGcmCipher(keyFile());
        String plain = "密码P@ss中文w ord~!#￥%&*（）：；";
        String encrypted = cipher.encrypt(plain);

        assertThat(cipher.decrypt(encrypted)).isEqualTo(plain);
    }

    @Test
    void samePlaintextEncryptsToDifferentCiphertexts() throws Exception {
        AesGcmCipher cipher = new AesGcmCipher(keyFile());
        String c1 = cipher.encrypt("same-plain");
        String c2 = cipher.encrypt("same-plain");

        assertThat(c1).isNotEqualTo(c2);
        assertThat(cipher.decrypt(c1)).isEqualTo("same-plain");
        assertThat(cipher.decrypt(c2)).isEqualTo("same-plain");
    }

    @Test
    void ciphertextDoesNotContainPlaintext() throws Exception {
        AesGcmCipher cipher = new AesGcmCipher(keyFile());
        String plain = "my-secret-password-123";
        String encrypted = cipher.encrypt(plain);

        // Base64 密文中不能直接找到明文
        assertThat(encrypted).doesNotContain(plain);
        // 去除 padding 后逐段检查也无明文
        assertThat(new String(java.util.Base64.getDecoder().decode(encrypted)))
                .doesNotContain(plain);
    }

    @Test
    void keyFileCreatedOnceAndReused() throws Exception {
        Path keyFile = keyFile();
        AesGcmCipher cipher = new AesGcmCipher(keyFile());
        cipher.encrypt("first");

        assertThat(keyFile).exists();
        String content1 = Files.readString(keyFile);

        cipher.encrypt("second");
        String content2 = Files.readString(keyFile);

        assertThat(content1).isEqualTo(content2);
    }

    @Test
    void wrongKeyThrowsWrappedAEADBadTag() throws Exception {
        Path encryptKeyFile = tempDir.resolve("key-a.key");
        Path decryptKeyFile = tempDir.resolve("key-b.key");

        AesGcmCipher encryptor = new AesGcmCipher(encryptKeyFile);
        AesGcmCipher decryptor = new AesGcmCipher(decryptKeyFile);

        String encrypted = encryptor.encrypt("secret");
        assertThatThrownBy(() -> decryptor.decrypt(encrypted))
                .isInstanceOf(IllegalStateException.class)
                .hasCauseInstanceOf(javax.crypto.AEADBadTagException.class);
    }
}
