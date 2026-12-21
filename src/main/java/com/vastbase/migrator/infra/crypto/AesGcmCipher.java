package com.vastbase.migrator.infra.crypto;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * AES-256-GCM 密码加密组件（技术方案 §8）。
 * 密钥文件首次使用时自动生成（Base64 编码 256-bit 密钥），后续复用。
 * 输出格式：Base64(iv[12B] + GCM 密文)，随机 iv。
 */
public class AesGcmCipher {

    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";

    private final Path keyFile;
    private final SecureRandom random = new SecureRandom();
    private volatile byte[] keyCache;

    public AesGcmCipher(Path keyFile) {
        this.keyFile = keyFile.toAbsolutePath().normalize();
    }

    public String encrypt(String plain) {
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            byte[] iv = new byte[IV_LENGTH];
            random.nextBytes(iv);
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key(), "AES"),
                    new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(encrypted, 0, out, iv.length, encrypted.length);
            return Base64.getEncoder().encodeToString(out);
        } catch (GeneralSecurityException | IOException e) {
            throw new IllegalStateException("密码加密失败", e);
        }
    }

    public String decrypt(String cipherText) {
        try {
            byte[] all = Base64.getDecoder().decode(cipherText);
            if (all.length <= IV_LENGTH) {
                throw new GeneralSecurityException("密文格式非法");
            }
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key(), "AES"),
                    new GCMParameterSpec(TAG_BITS, all, 0, IV_LENGTH));
            byte[] plain = cipher.doFinal(all, IV_LENGTH, all.length - IV_LENGTH);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            // 密钥不匹配时 cause 为 AEADBadTagException，便于调用方识别
            throw new IllegalStateException("密码解密失败", e);
        } catch (IOException e) {
            throw new IllegalStateException("密码解密失败", e);
        }
    }

    /** 懒加载密钥：首次生成并落盘，后续直接读文件 */
    private byte[] key() throws IOException {
        byte[] cached = keyCache;
        if (cached != null) {
            return cached;
        }
        synchronized (this) {
            cached = keyCache;
            if (cached != null) {
                return cached;
            }
            if (Files.exists(keyFile)) {
                byte[] key = Base64.getDecoder().decode(Files.readString(keyFile).trim());
                keyCache = key;
                return key;
            }
            byte[] key = new byte[32];
            random.nextBytes(key);
            Files.createDirectories(keyFile.getParent());
            Files.writeString(keyFile, Base64.getEncoder().encodeToString(key),
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
            keyCache = key;
            return key;
        }
    }
}
