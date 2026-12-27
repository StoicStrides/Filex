import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;

/**
 * Signs a version of Filex, so that devices can pass it on to each other: java Seal.java <file> <kind> <build> [beside].
 * It's put at the end of the file, or in a file beside it. The app checks it in Seal.kt.
 */
class Seal {
    static final int LENGTH = 4096;

    public static void main(String[] args) throws Exception {
        Path file = Path.of(args[0]);
        char[] password = System.getenv("FILEX_KEYSTORE_PASSWORD").toCharArray();
        KeyStore keys = KeyStore.getInstance(new File(System.getenv("FILEX_KEYSTORE")), password);
        PrivateKey key = (PrivateKey) keys.getKey("filex", password);

        MessageDigest sum = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new DigestInputStream(Files.newInputStream(file), sum)) { in.transferTo(OutputStream.nullOutputStream()); }
        String says = String.join("\n", "FILEX SEAL 1", args[1], args[2], Long.toString(Files.size(file)), HexFormat.of().formatHex(sum.digest()));
        Signature s = Signature.getInstance("SHA256withRSA");
        s.initSign(key);
        s.update(says.getBytes(StandardCharsets.US_ASCII));
        byte[] seal = Arrays.copyOf((says + "\n" + Base64.getEncoder().encodeToString(s.sign())).getBytes(StandardCharsets.US_ASCII), LENGTH);
        if (args.length > 3) Files.write(Path.of(file + ".seal"), seal);
        else Files.write(file, seal, StandardOpenOption.APPEND);
    }
}
