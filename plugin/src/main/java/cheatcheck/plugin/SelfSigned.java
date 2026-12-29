package cheatcheck.plugin;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;

/**
 * Makes the website's own certificate once and keeps it, so traffic is encrypted without a domain.
 * The apps remember this certificate when they link and refuse any other. Do not delete the file.
 */
final class SelfSigned {
    private static final char[] PASS = "cheatcheck".toCharArray();
    private static final byte[] SHA256_RSA = {0x30, 0x0d, 0x06, 0x09, 0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d, 1, 1, 0x0b, 5, 0};

    private SelfSigned() {
    }

    static SSLContext context(File file) throws IOException, GeneralSecurityException {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        if (file.isFile()) {
            try (InputStream in = new FileInputStream(file)) {
                ks.load(in, PASS);
            }
        } else {
            ks.load(null, PASS);
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(2048);
            KeyPair kp = g.generateKeyPair();
            ks.setKeyEntry("web", kp.getPrivate(), PASS, new Certificate[]{certificate(kp)});
            try (OutputStream out = new FileOutputStream(file)) {
                ks.store(out, PASS);
            }
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, PASS);
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, null);
        return ctx;
    }

    private static Certificate certificate(KeyPair kp) throws GeneralSecurityException {
        byte[] cn = der(0x30, der(0x31, der(0x30, new byte[]{0x06, 3, 0x55, 4, 3}, der(0x0c, ascii("CheatCheck")))));
        byte[] tbs = der(0x30,
                der(0xa0, der(0x02, new byte[]{2})),
                der(0x02, new BigInteger(120, new SecureRandom()).setBit(100).toByteArray()),
                SHA256_RSA, cn,
                der(0x30, der(0x17, ascii("250101000000Z")), der(0x17, ascii("491231235959Z"))),
                cn, kp.getPublic().getEncoded());
        Signature s = Signature.getInstance("SHA256withRSA");
        s.initSign(kp.getPrivate());
        s.update(tbs);
        byte[] cert = der(0x30, tbs, SHA256_RSA, der(0x03, new byte[]{0}, s.sign()));
        return CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(cert));
    }

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] der(int tag, byte[]... parts) {
        int len = 0;
        for (byte[] p : parts) len += p.length;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        if (len < 128) out.write(len);
        else if (len < 256) {
            out.write(0x81);
            out.write(len);
        } else {
            out.write(0x82);
            out.write(len >> 8);
            out.write(len);
        }
        for (byte[] p : parts) out.write(p, 0, p.length);
        return out.toByteArray();
    }
}
