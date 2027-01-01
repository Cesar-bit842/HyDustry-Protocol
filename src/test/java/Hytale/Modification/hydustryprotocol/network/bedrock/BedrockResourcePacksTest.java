package Hytale.Modification.hydustryprotocol.network.bedrock;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;

final class BedrockResourcePacksTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void disabledValidationReusesHashCacheUntilMetadataChanges() throws IOException {
        Path packFile = temporaryDirectory.resolve("sample.mcpack");
        long fixedTimestamp = 1_700_000_000_000L;
        writePack(packFile, (byte) 1);
        Files.setLastModifiedTime(packFile, FileTime.fromMillis(fixedTimestamp));
        long originalSize = Files.size(packFile);
        String protocolId = "00000000-0000-0000-0000-000000000001_1.0.0";
        byte[] originalHash = BedrockResourcePacks.load(temporaryDirectory, true)
                .findByProtocolId(protocolId).sha256();

        writePack(packFile, (byte) 2);
        Files.setLastModifiedTime(packFile, FileTime.fromMillis(fixedTimestamp));
        assertEquals(originalSize, Files.size(packFile));

        byte[] cachedHash = BedrockResourcePacks.load(temporaryDirectory, false)
                .findByProtocolId(protocolId).sha256();
        byte[] validatedHash = BedrockResourcePacks.load(temporaryDirectory, true)
                .findByProtocolId(protocolId).sha256();

        assertArrayEquals(originalHash, cachedHash);
        assertFalse(Arrays.equals(originalHash, validatedHash));
    }

    private static void writePack(Path path, byte content) throws IOException {
        String manifest = """
                {"header":{"uuid":"00000000-0000-0000-0000-000000000001","version":[1,0,0]},"modules":[{"type":"resources"}]}
                """;
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(path))) {
            putStored(zip, "manifest.json", manifest.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            putStored(zip, "payload.bin", new byte[]{content, 0, 0, 0});
        }
    }

    private static void putStored(ZipOutputStream zip, String name, byte[] data) throws IOException {
        CRC32 crc = new CRC32();
        crc.update(data);
        ZipEntry entry = new ZipEntry(name);
        entry.setMethod(ZipEntry.STORED);
        entry.setSize(data.length);
        entry.setCompressedSize(data.length);
        entry.setCrc(crc.getValue());
        entry.setTime(1_700_000_000_000L);
        zip.putNextEntry(entry);
        zip.write(data);
        zip.closeEntry();
    }
}
