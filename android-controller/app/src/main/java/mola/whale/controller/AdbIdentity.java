package mola.whale.controller;

import android.content.Context;

import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

import java.io.File;
import java.math.BigInteger;
import java.nio.file.Files;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Date;
import javax.security.auth.x500.X500Principal;

public class AdbIdentity {
    private final File directory, keyFile, certificateFile;
    private PrivateKey privateKey;
    private Certificate certificate;

    public AdbIdentity(Context context) {
        directory = new File(context.getFilesDir(), "adb-identity"); directory.mkdirs();
        keyFile = new File(directory, "adbkey.pk8"); certificateFile = new File(directory, "adbkey.crt");
    }
    public synchronized PrivateKey privateKey() throws Exception { load(); return privateKey; }
    public synchronized Certificate certificate() throws Exception { load(); return certificate; }

    private void load() throws Exception {
        if (privateKey != null && certificate != null) return;
        if (keyFile.isFile() && certificateFile.isFile()) {
            PrivateKey key = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Files.readAllBytes(keyFile.toPath())));
            Certificate cert = CertificateFactory.getInstance("X.509").generateCertificate(Files.newInputStream(certificateFile.toPath()));
            privateKey = key; certificate = cert; return;
        }
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA"); generator.initialize(2048);
        KeyPair generated = generator.generateKeyPair(); long now = System.currentTimeMillis();
        X500Principal subject = new X500Principal("CN=dsh-whale-controller");
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(subject, BigInteger.valueOf(now), new Date(now - 60000), new Date(now + 30L * 365 * 86400000L), subject, generated.getPublic());
        Certificate cert = new JcaX509CertificateConverter().getCertificate(builder.build(new JcaContentSignerBuilder("SHA256withRSA").build(generated.getPrivate())));
        Files.write(keyFile.toPath(), generated.getPrivate().getEncoded()); Files.write(certificateFile.toPath(), cert.getEncoded());
        keyFile.setReadable(false, false); keyFile.setReadable(true, true); certificateFile.setReadable(false, false); certificateFile.setReadable(true, true);
        privateKey = generated.getPrivate(); certificate = cert;
    }
}
