import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;

public class NtfyPublish {
    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("Usage: NtfyPublish <topic> <keyBase64>");
            System.exit(1);
        }
        String topic = args[0];
        byte[] key = Base64.getDecoder().decode(args[1]);
        long ts = System.currentTimeMillis();
        String json = "{"
                + "\"v\":1,"
                + "\"id\":\"" + UUID.randomUUID() + "\","
                + "\"text\":\"geo:25.300000,51.500000?q=Relay%20Test\","
                + "\"label\":\"Relay Test\","
                + "\"from\":\"TestBot\","
                + "\"ts\":" + ts
                + "}";
        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        byte[] encrypted = cipher.doFinal(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        ByteBuffer buf = ByteBuffer.allocate(iv.length + encrypted.length);
        buf.put(iv).put(encrypted);
        String body = Base64.getEncoder().encodeToString(buf.array());
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("https://ntfy.sh/" + topic))
                .header("Content-Type", "text/plain")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> res = HttpClient.newHttpClient().send(req, HttpResponse.BodyHandlers.ofString());
        System.out.println("HTTP " + res.statusCode());
        System.out.println(res.body());
    }
}
