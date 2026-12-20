// For the published AABs only. A streaming JAR reader can miss a late manifest.
// Check the authenticated central-directory view AND compare every streamed ZIP byte.
import java.io.BufferedInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSigner;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

class VerifyBundle {
    static String sha(InputStream in) throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[64 * 1024];
        for (int n; (n = in.read(buffer)) != -1; ) digest.update(buffer, 0, n);
        return HexFormat.of().formatHex(digest.digest());
    }

    public static void main(String[] args) throws Exception {
        Path file = Path.of(args[0]);
        String expected = args[1];
        Map<String, String> data = new HashMap<>();
        int signed = 0;
        try (JarFile jar = new JarFile(file.toFile(), true)) {
            if (jar.getManifest() == null) throw new AssertionError("Missing signing manifest");
            var entries = jar.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                String name = entry.getName();
                try (InputStream in = jar.getInputStream(entry)) {
                    if (data.put(name, sha(in)) != null) throw new AssertionError("Duplicate " + name);
                }
                if (entry.isDirectory() || name.matches("META-INF/(?:MANIFEST\\.MF|[^/]+\\.(?:SF|RSA|DSA|EC))")) continue;
                CodeSigner[] signers = entry.getCodeSigners();
                if (signers == null || signers.length != 1) throw new AssertionError("Signer count " + name);
                var certificate = signers[0].getSignerCertPath().getCertificates().getFirst();
                String actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded()));
                if (!actual.equals(expected)) throw new AssertionError("Signer " + name);
                signed++;
            }
        }
        int count = 0, manifest = 0;
        try (var zip = new ZipInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                String name = entry.getName();
                count++;
                if ("META-INF/MANIFEST.MF".equals(name)) manifest = count;
                if (!sha(zip).equals(data.remove(name))) throw new AssertionError("Content differs " + name);
            }
        }
        if (!data.isEmpty() || manifest == 0 || signed == 0) throw new AssertionError("Missing entries");
        System.out.printf("%s\t%d\t%d\t%d\t%s%n", file.getFileName(), count, signed, manifest, expected);
    }
}
