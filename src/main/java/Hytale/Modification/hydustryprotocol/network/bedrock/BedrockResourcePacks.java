package Hytale.Modification.hydustryprotocol.network.bedrock;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.netty.buffer.Unpooled;
import org.cloudburstmc.protocol.bedrock.data.ResourcePackType;
import org.cloudburstmc.protocol.bedrock.packet.ResourcePackChunkDataPacket;
import org.cloudburstmc.protocol.bedrock.packet.ResourcePackChunkRequestPacket;
import org.cloudburstmc.protocol.bedrock.packet.ResourcePackDataInfoPacket;
import org.cloudburstmc.protocol.bedrock.packet.ResourcePackStackPacket;
import org.cloudburstmc.protocol.bedrock.packet.ResourcePacksInfoPacket;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class BedrockResourcePacks {
    public static final int CHUNK_SIZE = 1_048_576;

    private final List<Pack> packs;
    private final Map<UUID, Pack> packsById;

    private BedrockResourcePacks(List<Pack> packs) {
        this.packs = List.copyOf(packs);
        this.packsById = packs.stream().collect(Collectors.toUnmodifiableMap(Pack::id, Function.identity()));
    }

    public static BedrockResourcePacks load(Path directory) {
        return load(directory, true);
    }

    public static BedrockResourcePacks load(Path directory, boolean validatePackFiles) {
        try (var files = Files.list(directory)) {
            List<Pack> packs = new ArrayList<>();
            Set<UUID> packIds = new HashSet<>();
            Properties cachedHashes = validatePackFiles ? new Properties() : readHashCache(directory);
            Properties updatedHashes = new Properties();
            for (Path file : files.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().toLowerCase().endsWith(".mcpack"))
                    .sorted()
                    .toList()) {
                Pack pack = loadPack(file, validatePackFiles, cachedHashes, updatedHashes);
                if (!packIds.add(pack.id())) {
                    throw new IOException("Resource packs must have unique header UUIDs: " + file);
                }
                packs.add(pack);
            }
            if (!updatedHashes.isEmpty()) {
                writeHashCache(directory, updatedHashes);
            }
            return new BedrockResourcePacks(packs);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to scan Bedrock resource packs in " + directory, e);
        }
    }

    public int size() {
        return packs.size();
    }

    public ResourcePacksInfoPacket createInfoPacket() {
        ResourcePacksInfoPacket packet = new ResourcePacksInfoPacket();
        packet.setForcedToAccept(false);
        packet.setHasAddonPacks(packs.stream().anyMatch(pack -> pack.type() == ResourcePackType.DATA_ADD_ON));
        packet.setVibrantVisualsForceDisabled(true);
        packet.setWorldTemplateId(new UUID(0, 0));
        packet.setWorldTemplateVersion("");
        for (Pack pack : packs) {
            ResourcePacksInfoPacket.Entry entry = new ResourcePacksInfoPacket.Entry(
                    pack.id(),
                    pack.version(),
                    pack.size(),
                    "",
                    "",
                    "",
                    false,
                    false,
                    pack.type() == ResourcePackType.DATA_ADD_ON,
                    ""
            );
            if (pack.type() == ResourcePackType.RESOURCES) {
            packet.getResourcePackInfos().add(entry);
            } else {
            packet.getBehaviorPackInfos().add(entry);
            }
        }
        return packet;
    }

    public ResourcePackStackPacket createStackPacket() {
        ResourcePackStackPacket packet = new ResourcePackStackPacket();
        packet.setForcedToAccept(false);
        packet.setGameVersion(org.cloudburstmc.protocol.bedrock.codec.v2259.Bedrock_v2259.CODEC.getMinecraftVersion());
        for (Pack pack : packs) {
            ResourcePackStackPacket.Entry entry = new ResourcePackStackPacket.Entry(
                    pack.id().toString(),
                    pack.version(),
                    ""
            );
            if (pack.type() == ResourcePackType.RESOURCES) {
                packet.getResourcePacks().add(entry);
            } else {
                packet.getBehaviorPacks().add(entry);
            }
        }
        return packet;
    }

    public ResourcePackDataInfoPacket createDataInfoPacket(Pack pack) {
        ResourcePackDataInfoPacket packet = new ResourcePackDataInfoPacket();
        packet.setPackId(pack.id());
        packet.setPackVersion(pack.version());
        packet.setChunkCount((pack.size() + CHUNK_SIZE - 1) / CHUNK_SIZE);
        packet.setCompressedPackSize(pack.size());
        packet.setMaxChunkSize(CHUNK_SIZE);
        packet.setHash(pack.sha256());
        packet.setPremium(false);
        packet.setType(pack.type());
        return packet;
    }

    public ResourcePackChunkDataPacket createChunkPacket(ResourcePackChunkRequestPacket request) throws IOException {
        Pack pack = packsById.get(request.getPackId());
        if (pack == null || !pack.version().equals(request.getPackVersion())) {
            throw new IOException("Unknown Bedrock resource pack");
        }
        if (request.getChunkIndex() < 0) {
            throw new IOException("Invalid resource pack chunk index");
        }

        long offset = (long) request.getChunkIndex() * CHUNK_SIZE;
        if (offset >= pack.size()) {
            throw new IOException("Resource pack chunk index exceeds pack size");
        }

        int length = (int) Math.min(CHUNK_SIZE, pack.size() - offset);
        byte[] chunk = new byte[length];
        try (FileChannel channel = FileChannel.open(pack.file(), StandardOpenOption.READ)) {
            channel.position(offset);
            ByteBuffer buffer = ByteBuffer.wrap(chunk);
            while (buffer.hasRemaining()) {
                if (channel.read(buffer) < 0) {
                    throw new IOException("Unexpected end of resource pack");
                }
            }
        }

        ResourcePackChunkDataPacket packet = new ResourcePackChunkDataPacket();
        packet.setPackId(pack.id());
        packet.setPackVersion(pack.version());
        packet.setChunkIndex(request.getChunkIndex());
        packet.setProgress(offset);
        packet.setData(Unpooled.wrappedBuffer(chunk));
        return packet;
    }

    public Pack findByProtocolId(String id) {
        if (id == null) {
            return null;
        }
        int separator = id.lastIndexOf('_');
        if (separator <= 0 || separator == id.length() - 1) {
            return null;
        }
        try {
            Pack pack = packsById.get(UUID.fromString(id.substring(0, separator)));
            return pack != null && pack.version().equals(id.substring(separator + 1)) ? pack : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static Pack loadPack(
            Path file,
            boolean validatePackFiles,
            Properties cachedHashes,
            Properties updatedHashes
    ) throws IOException {
        JsonObject manifest;
        try (ZipFile zip = new ZipFile(file.toFile())) {
            ZipEntry entry = zip.getEntry("manifest.json");
            if (entry == null || entry.getSize() > 1_048_576) {
                throw new IOException("Resource pack must contain a manifest.json under 1 MiB: " + file);
            }
            try (InputStream input = zip.getInputStream(entry)) {
                byte[] json = input.readNBytes(1_048_577);
                if (json.length > 1_048_576) {
                    throw new IOException("Resource pack manifest exceeds 1 MiB: " + file);
                }
                JsonElement parsed = JsonParser.parseString(new String(json, java.nio.charset.StandardCharsets.UTF_8));
                if (!parsed.isJsonObject()) {
                    throw new IOException("Resource pack manifest must be a JSON object: " + file);
                }
                manifest = parsed.getAsJsonObject();
            } catch (RuntimeException e) {
                throw new IOException("Invalid resource pack manifest: " + file, e);
            }
        }

        JsonElement headerElement = manifest.get("header");
        if (headerElement == null || !headerElement.isJsonObject()) {
            throw new IOException("Resource pack manifest is missing its header: " + file);
        }
        JsonObject header = headerElement.getAsJsonObject();

        UUID id;
        try {
            JsonElement uuidElement = header.get("uuid");
            if (uuidElement == null || !uuidElement.isJsonPrimitive()) {
                throw new IllegalArgumentException("header UUID must be a string");
            }
            id = UUID.fromString(uuidElement.getAsString());
        } catch (RuntimeException e) {
            throw new IOException("Resource pack manifest has an invalid header UUID: " + file, e);
        }
        JsonElement versionElement = header.get("version");
        if (versionElement == null || !versionElement.isJsonArray()) {
            throw new IOException("Resource pack manifest is missing its header version: " + file);
        }
        String version = readVersion(versionElement.getAsJsonArray(), file);
        long size = Files.size(file);
        if (size == 0) {
            throw new IOException("Resource pack file is empty: " + file);
        }
        long modified = Files.getLastModifiedTime(file).toMillis();
        String cacheKey = file.getFileName().toString();
        byte[] digest = cachedDigest(cachedHashes.getProperty(cacheKey), size, modified, validatePackFiles);
        if (digest == null) {
            digest = sha256(file);
        }
        updatedHashes.setProperty(cacheKey, size + "|" + modified + "|" + HexFormat.of().formatHex(digest));
        return new Pack(id, version, readType(manifest, file), file, size, digest);
    }

    private static byte[] cachedDigest(String value, long size, long modified, boolean validatePackFiles) {
        if (validatePackFiles || value == null) {
            return null;
        }
        String[] parts = value.split("\\|", -1);
        if (parts.length != 3 || !parts[0].equals(Long.toString(size))
                || !parts[1].equals(Long.toString(modified)) || !parts[2].matches("[0-9a-f]{64}")) {
            return null;
        }
        return HexFormat.of().parseHex(parts[2]);
    }

    private static Properties readHashCache(Path directory) throws IOException {
        Properties cache = new Properties();
        Path cacheFile = directory.resolve(".hydustryprotocol-mcpack-hashes.properties");
        if (Files.exists(cacheFile)) {
            if (!Files.isRegularFile(cacheFile)) {
                throw new IOException("Bedrock resource pack hash cache is not a file: " + cacheFile);
            }
            try (InputStream input = Files.newInputStream(cacheFile)) {
                try {
                    cache.load(input);
                } catch (IllegalArgumentException e) {
                    throw new IOException("Bedrock resource pack hash cache is invalid: " + cacheFile, e);
                }
            }
        }
        return cache;
    }

    private static void writeHashCache(Path directory, Properties hashes) throws IOException {
        Path temporaryFile = Files.createTempFile(directory, ".hydustryprotocol-mcpack-hashes-", ".tmp");
        IOException failure = null;
        try {
            try (var output = Files.newOutputStream(temporaryFile)) {
                hashes.store(output, "Bedrock resource pack SHA-256 cache");
            }
            try {
                Files.move(temporaryFile, directory.resolve(".hydustryprotocol-mcpack-hashes.properties"),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(temporaryFile, directory.resolve(".hydustryprotocol-mcpack-hashes.properties"),
                        StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            failure = e;
            throw e;
        } finally {
            try {
                Files.deleteIfExists(temporaryFile);
            } catch (IOException cleanupFailure) {
                if (failure != null) {
                    failure.addSuppressed(cleanupFailure);
                } else {
                    throw cleanupFailure;
                }
            }
        }
    }

    private static ResourcePackType readType(JsonObject manifest, Path file) throws IOException {
        JsonElement modulesElement = manifest.get("modules");
        if (modulesElement == null || !modulesElement.isJsonArray()) {
            throw new IOException("Bedrock pack manifest is missing its modules array: " + file);
        }

        ResourcePackType type = null;
        for (JsonElement element : modulesElement.getAsJsonArray()) {
            if (!element.isJsonObject()) {
                throw new IOException("Bedrock pack manifest has an invalid module entry: " + file);
            }
            JsonElement moduleType = element.getAsJsonObject().get("type");
            if (moduleType == null || !moduleType.isJsonPrimitive()) {
                throw new IOException("Bedrock pack manifest has a module without a type: " + file);
            }
            ResourcePackType modulePackType = switch (moduleType.getAsString()) {
                case "resources" -> ResourcePackType.RESOURCES;
                case "data" -> ResourcePackType.DATA_ADD_ON;
                default -> throw new IOException(
                        "Unsupported Bedrock pack module type '" + moduleType.getAsString() + "' in " + file
                );
            };
            if (type != null && type != modulePackType) {
                throw new IOException("A Bedrock pack cannot mix resource and behavior modules: " + file);
            }
            type = modulePackType;
        }
        if (type == null) {
            throw new IOException("Bedrock pack manifest has no modules: " + file);
        }
        return type;
    }

    private static String readVersion(JsonArray version, Path file) throws IOException {
        if (version == null || version.size() != 3) {
            throw new IOException("Resource pack manifest requires a three-part header version: " + file);
        }
        try {
            StringBuilder result = new StringBuilder();
            for (int i = 0; i < version.size(); i++) {
                JsonElement component = version.get(i);
                if (!component.isJsonPrimitive() || !component.getAsJsonPrimitive().isNumber()) {
                    throw new IllegalArgumentException("version components must be integers");
                }
                String value = component.getAsString();
                if (!value.matches("0|[1-9][0-9]*")) {
                    throw new IllegalArgumentException("version components must be non-negative integers");
                }
                if (i > 0) {
                    result.append('.');
                }
                result.append(value);
            }
            return result.toString();
        } catch (RuntimeException e) {
            throw new IOException("Resource pack manifest has an invalid header version: " + file, e);
        }
    }

    private static byte[] sha256(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = Files.newInputStream(file)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    digest.update(buffer, 0, read);
                }
            }
            return digest.digest();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    public record Pack(UUID id, String version, ResourcePackType type, Path file, long size, byte[] sha256) {
        public Pack {
            sha256 = sha256.clone();
        }

        @Override
        public byte[] sha256() {
            return sha256.clone();
        }
    }
}
