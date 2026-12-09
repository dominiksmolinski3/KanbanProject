package pl.myproject.kanbanproject2.messaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class KeyLogVectorsTest {

    private static final Path FILE = Path.of("src/test/resources/key-log-vectors.json");
    private static final String SECRET = "key log test vectors secret";
    private static final Instant SIGNED_AT = Instant.parse("2026-12-09T10:00:00.000Z");
    private static final ObjectMapper JSON = new ObjectMapper();

    private static String b64(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }

    private static byte[] unb64(JsonNode node) {
        return Base64.getDecoder().decode(node.asText());
    }

    private static List<byte[]> leafHashes(int count) {
        List<byte[]> leaves = new ArrayList<>();
        byte[] prev = null;
        for (int i = 0; i < count; i++) {
            byte[] subject = new byte[]{(byte) (10 + i)};
            byte[] hash = KeyDirectory.entryHash(prev, KeyChange.DEVICE_ADDED, subject);
            leaves.add(LogLeaf.hashOf(100 + i % 3, hash));
            prev = hash;
        }
        return leaves;
    }

    private static ArrayNode entries(int count) {
        ArrayNode entries = JSON.createArrayNode();
        byte[] prev = null;
        for (int i = 0; i < count; i++) {
            byte[] subject = new byte[]{(byte) (10 + i)};
            byte[] hash = KeyDirectory.entryHash(prev, KeyChange.DEVICE_ADDED, subject);
            ObjectNode entry = JSON.createObjectNode();
            entry.put("userId", 100 + i % 3);
            entry.put("entryHash", b64(hash));
            entries.add(entry);
            prev = hash;
        }
        return entries;
    }

    private static ArrayNode array(List<byte[]> values) {
        ArrayNode node = JSON.createArrayNode();
        values.forEach(value -> node.add(b64(value)));
        return node;
    }

    private static ObjectNode head(MerkleTree tree, LogSigner signer, int size) {
        byte[] root = tree.root(size);
        LogSigner.HeadSignatures signatures = signer.sign(size, root, SIGNED_AT);
        ObjectNode head = JSON.createObjectNode();
        head.put("keyId", signer.keyId());
        head.put("treeSize", size);
        head.put("rootHash", b64(root));
        head.put("signedAt", SIGNED_AT.toEpochMilli());
        head.put("signature", b64(signatures.signature()));
        head.put("signatureMlDsa", b64(signatures.signatureMlDsa()));
        return head;
    }

    private static ObjectNode generate() {
        List<byte[]> leaves = leafHashes(7);
        MerkleTree tree = new MerkleTree(index -> leaves.get((int) index));
        LogSigner signer = new LogSigner(new MessagingProperties(true, "", SECRET));
        ObjectNode root = JSON.createObjectNode();
        root.put("keyId", signer.keyId());
        root.put("publicKey", b64(signer.publicKey()));
        root.put("publicKeyMlDsa", b64(signer.publicKeyMlDsa()));
        root.set("entries", entries(7));
        root.set("leafHashes", array(leaves));
        root.set("heads", JSON.createArrayNode().add(head(tree, signer, 3)).add(head(tree, signer, 7)));
        ObjectNode inclusion = JSON.createObjectNode();
        inclusion.put("leafIndex", 4);
        inclusion.put("treeSize", 7);
        inclusion.set("proof", array(tree.inclusionProof(4, 7)));
        root.set("inclusion", inclusion);
        ObjectNode consistency = JSON.createObjectNode();
        consistency.put("from", 3);
        consistency.put("to", 7);
        consistency.set("proof", array(tree.consistencyProof(3, 7)));
        root.set("consistency", consistency);
        return root;
    }

    @Test
    @DisplayName("the committed vectors the frontend checks against still verify with the backend's own code")
    void vectorsStillVerify() throws IOException {
        if (System.getProperty("regenerateKeyLogVectors") != null) {
            Files.writeString(FILE, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(generate()) + "\n");
        }
        JsonNode vectors = JSON.readTree(Files.readString(FILE));
        List<byte[]> leaves = leafHashes(7);
        MerkleTree tree = new MerkleTree(index -> leaves.get((int) index));

        JsonNode heads = vectors.get("heads");
        for (JsonNode head : heads) {
            int size = head.get("treeSize").asInt();
            byte[] rootHash = unb64(head.get("rootHash"));
            assertThat(rootHash).isEqualTo(tree.root(size));
            byte[] message = LogSigner.headBytes(size, rootHash, Instant.ofEpochMilli(head.get("signedAt").asLong()));
            assertThat(IdentitySignatures.verify(unb64(vectors.get("publicKey")), unb64(head.get("signature")),
                    LogSigner.HEAD_ED25519, message)).isTrue();
            assertThat(IdentitySignatures.verifyMlDsa(unb64(vectors.get("publicKeyMlDsa")),
                    unb64(head.get("signatureMlDsa")), LogSigner.HEAD_ML_DSA, message)).isTrue();
        }

        JsonNode inclusion = vectors.get("inclusion");
        List<byte[]> inclusionProof = new ArrayList<>();
        inclusion.get("proof").forEach(node -> inclusionProof.add(unb64(node)));
        assertThat(MerkleTree.verifyInclusion(leaves.get(inclusion.get("leafIndex").asInt()),
                inclusion.get("leafIndex").asLong(), inclusion.get("treeSize").asLong(), inclusionProof,
                tree.root(7))).isTrue();

        JsonNode consistency = vectors.get("consistency");
        List<byte[]> consistencyProof = new ArrayList<>();
        consistency.get("proof").forEach(node -> consistencyProof.add(unb64(node)));
        assertThat(MerkleTree.verifyConsistency(consistency.get("from").asLong(), consistency.get("to").asLong(),
                consistencyProof, tree.root(3), tree.root(7))).isTrue();
    }
}
