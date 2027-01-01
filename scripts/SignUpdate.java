import java.nio.file.*;
import java.security.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

class SignUpdate {
    static String hash(String file) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(Files.readAllBytes(Path.of("dist", file))));
    }

    public static void main(String[] args) throws Exception {
        var info = new Properties();
        try (var input = Files.newInputStream(Path.of("version.properties"))) { info.load(input); }
        var v = info.getProperty("version");
        if (!v.matches("[0-9]+[.][0-9]+[.][0-9]+")) throw new IllegalArgumentException("Invalid version");
        var message = String.join(" ", "Kadr-update-v1", v, Integer.toString(Integer.parseInt(info.getProperty("build"))),
                hash("Kadr-"+v+".apk"), hash("Kadr-"+v+".pkg"), hash("Kadr-macOS-"+v+".zip"));
        var dir = Path.of(System.getenv("KADR_SIGNING_DIR"));
        var password = Files.readAllLines(dir.resolve("password")).get(0).toCharArray();
        var store = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(dir.resolve("frame.p12"))) { store.load(input, password); }
        var signer = Signature.getInstance("SHA256withRSA");
        signer.initSign((PrivateKey)store.getKey("frame",password));
        Arrays.fill(password,'\0');
        signer.update(message.getBytes(UTF_8));
        var signature = signer.sign();
        signer.initVerify(store.getCertificate("frame"));
        signer.update(message.getBytes(UTF_8));
        if (!signer.verify(signature) || signature.length != 384) throw new SignatureException();
        Files.writeString(Path.of("dist/update.txt"), message+"\n"+Base64.getEncoder().encodeToString(signature)+"\n");
    }
}
