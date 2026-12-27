package Hytale.Modification.hydustryprotocol.network.bedrock;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.hypixel.hytale.logger.HytaleLogger;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import org.cloudburstmc.nbt.NbtMap;
import org.cloudburstmc.nbt.NbtMapBuilder;
import org.cloudburstmc.nbt.NbtType;
import org.cloudburstmc.protocol.bedrock.data.BlockPropertyData;
import org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition;
import org.cloudburstmc.protocol.bedrock.data.definitions.SimpleBlockDefinition;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

public final class BedrockBlockRegistry {
    private static final HytaleLogger LOGGER = HytaleLogger.forEnclosingClass();
    private static final String REGISTRY_FILE = "hydustryprotocol_block_registry.json";
    private static final int CUSTOM_BLOCK_ID_START = 10_000;
    private static final Set<String> MATERIAL_FACES =
            Set.of("*", "up", "down", "north", "south", "east", "west");
    private static final Set<String> DIRECTIONAL_MATERIAL_FACES =
            Set.of("up", "down", "north", "south", "east", "west");

    private final Map<Integer, BlockDefinition> definitionsByHytaleId;
    private final List<BlockPropertyData> blockProperties;
    private final BlockDefinition airDefinition;

    private BedrockBlockRegistry(
            Map<Integer, BlockDefinition> definitionsByHytaleId,
            List<BlockPropertyData> blockProperties,
            BlockDefinition airDefinition
    ) {
        this.definitionsByHytaleId = Map.copyOf(definitionsByHytaleId);
        this.blockProperties = List.copyOf(blockProperties);
        this.airDefinition = airDefinition;
    }

    public static BedrockBlockRegistry load(Path resourcePacksDirectory) throws IOException {
        Path metadata = resourcePacksDirectory.resolve(Path.of("Hytale Blocks", REGISTRY_FILE));
        if (!Files.isRegularFile(metadata)) {
            throw new IOException("Generated Hytale block registry is missing: " + metadata);
        }

        JsonObject registry;
        try (var reader = Files.newBufferedReader(metadata)) {
            JsonElement parsed = JsonParser.parseReader(reader);
            if (!parsed.isJsonObject()) {
                throw new IOException("Hytale block registry must be a JSON object: " + metadata);
            }
            registry = parsed.getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException("Could not parse Hytale block registry " + metadata, e);
        }
        JsonArray blocks = registry.getAsJsonArray("blocks");
        if (blocks == null) {
            throw new IOException("Hytale block registry has no blocks array: " + metadata);
        }

        List<BlockEntry> entries = readEntries(blocks, metadata);

        // Hashed block network IDs: a block is identified by the FNV-1a 32
        // hash of its {name, states} NBT instead of by its index in a palette
        // both sides must rebuild in the same order. That removes the need
        // for an embedded vanilla palette (and for declaring vanilla
        // data-driven blocks just to keep palette indices aligned), and a
        // custom block needs nothing extra for both sides to agree on its ID.
        // BedrockConnection must set StartGamePacket.blockNetworkIdsHashed.
        Map<Integer, BlockDefinition> definitions = new HashMap<>();
        List<BlockPropertyData> properties = new ArrayList<>(entries.size());
        int customBlockId = CUSTOM_BLOCK_ID_START;
        int skipped = 0;
        for (BlockEntry entry : entries) {
            // Hytale numeric block IDs are assigned at asset-load time and can
            // change between sessions, so the hytale_id cached in the
            // generated registry JSON goes stale. Resolve the current index
            // from the stable string ID on every startup instead.
            int hytaleBlockId = BlockType.getAssetMap().getIndex(entry.hytaleName());
            if (hytaleBlockId < 0) {
                skipped++;
                continue;
            }
                definitions.put((hytaleBlockId << 6) | entry.rotation(), new SimpleBlockDefinition(
                        entry.identifier(),
                        blockStateHash(entry.identifier()),
                        NbtMap.EMPTY
                ));
            properties.add(createBlockProperty(entry, customBlockId++));
        }
        BlockDefinition air = new SimpleBlockDefinition(
                "minecraft:air",
                blockStateHash("minecraft:air"),
                NbtMap.EMPTY
        );
        if (skipped > 0) {
            LOGGER.atWarning().log(
                    "Skipped " + skipped + " generated Hytale block(s) not present in the current asset registry"
            );
        }
        // Rotatable blocks register four yaw definitions under one entry,
        // so definitions can outnumber entries; duplicates would shrink it.
        if (definitions.size() < entries.size() - skipped) {
            throw new IOException("The generated Hytale registry contains duplicate numeric block IDs");
        }

        LOGGER.atInfo().log("Registered " + properties.size() + " Hytale custom blocks for Bedrock");
        return new BedrockBlockRegistry(definitions, properties, air);
    }

    public BlockDefinition get(int hytaleBlockId) {
        return get(hytaleBlockId, 0);
    }

    public BlockDefinition get(int hytaleBlockId, int rotation) {
        BlockDefinition definition =
                definitionsByHytaleId.get((hytaleBlockId << 6) | (rotation & 63));
        // Fallback: rotations we did not generate render unrotated.
        return definition != null
                ? definition
                : definitionsByHytaleId.get(hytaleBlockId << 6);
    }

    public BlockDefinition air() {
        return airDefinition;
    }

    public List<BlockPropertyData> blockProperties() {
        return blockProperties;
    }

    private static List<BlockEntry> readEntries(JsonArray blocks, Path metadata) throws IOException {
        List<BlockEntry> entries = new ArrayList<>(blocks.size());
        Set<String> hytaleNames = new HashSet<>();
        for (JsonElement element : blocks) {
            if (!element.isJsonObject()) {
                throw new IOException("Hytale block registry contains a non-object entry: " + metadata);
            }
            JsonObject block = element.getAsJsonObject();
            try {
                String hytaleName = block.get("hytale_name").getAsString();
                String identifier = block.get("identifier").getAsString();
                String geometry = block.get("geometry").getAsString();
                Map<String, MaterialEntry> materials = readMaterials(block);
                if (hytaleName.isBlank() || identifier.isBlank() || geometry.isBlank()) {
                    throw new IllegalArgumentException(
                            "block entries must contain a valid ID, identifier, and geometry"
                    );
                }
                JsonElement rotationElement = block.get("rotation");
                int rotation = rotationElement == null ? 0 : rotationElement.getAsInt();
                JsonElement rotatableElement = block.get("rotatable");
                boolean rotatable = rotatableElement != null
                        && rotatableElement.isJsonPrimitive()
                        && rotatableElement.getAsBoolean();
                if (!hytaleNames.add(hytaleName + "|" + rotation)) {
                    throw new IOException("Duplicate Hytale block in generated registry: " + hytaleName);
                }
                entries.add(new BlockEntry(hytaleName, identifier, geometry, materials, rotation, rotatable));
            } catch (RuntimeException e) {
                throw new IOException("Invalid Hytale block registry entry: " + block, e);
            }
        }
        entries.sort(Comparator.comparing(BlockEntry::identifier));
        if ((long) entries.size() + CUSTOM_BLOCK_ID_START > Integer.MAX_VALUE) {
            throw new IOException("The generated Hytale block registry is too large");
        }
        return entries;
    }

    private static Map<String, MaterialEntry> readMaterials(JsonObject block) {
        JsonObject materialData = block.getAsJsonObject("materials");
        if (materialData == null) {
            String texture = block.get("texture").getAsString();
            JsonElement renderMethodElement = block.get("render_method");
            String renderMethod = renderMethodElement == null
                    ? "opaque"
                    : renderMethodElement.getAsString();
            return Map.of("*", materialEntry(texture, renderMethod));
        }

        Map<String, MaterialEntry> materials = new TreeMap<>();
        for (Map.Entry<String, JsonElement> entry : materialData.entrySet()) {
            if (!MATERIAL_FACES.contains(entry.getKey()) || !entry.getValue().isJsonObject()) {
                throw new IllegalArgumentException("Invalid block material entry: " + entry.getKey());
            }
            JsonObject material = entry.getValue().getAsJsonObject();
            String texture = material.get("texture").getAsString();
            JsonElement renderMethodElement = material.get("render_method");
            String renderMethod = renderMethodElement == null
                    ? "opaque"
                    : renderMethodElement.getAsString();
            materials.put(entry.getKey(), materialEntry(texture, renderMethod));
        }
        if (materials.isEmpty()
                || (!materials.containsKey("*") && !materials.keySet().containsAll(DIRECTIONAL_MATERIAL_FACES))
                || (materials.containsKey("*") && materials.size() != 1)) {
            throw new IllegalArgumentException("Block materials must define either '*' or all six faces");
        }
        return Map.copyOf(materials);
    }

    private static MaterialEntry materialEntry(String texture, String renderMethod) {
        if (texture.isBlank() || !Set.of("opaque", "alpha_test", "blend").contains(renderMethod)) {
            throw new IllegalArgumentException("Block material has an invalid texture or render method");
        }
        return new MaterialEntry(texture, renderMethod);
    }

    /**
     * Hytale grass/foliage textures are grayscale and tinted by the biome;
     * without a Bedrock tint method they render white/gray. Heuristic until
     * the translator records tint data explicitly.
     */
    private static String tintMethodFor(String identifier, String face, String texture) {
        String name = (identifier + " " + texture).toLowerCase(java.util.Locale.ROOT);
        if (name.contains("grass") && !face.equals("down")) {
            return "grass";
        }
        if (name.contains("leaves") || name.contains("foliage")
                || name.contains("fern") || name.contains("vine")) {
            return "default_foliage";
        }
        return null;
    }

    private static BlockPropertyData createBlockProperty(BlockEntry entry, int blockId) {
        NbtMap geometry = NbtMap.builder()
                .putString("identifier", entry.geometry())
                .build();
        NbtMapBuilder materials = NbtMap.builder();
        entry.materials().forEach((face, materialEntry) -> {
            // Tints are baked into the generated textures by ItemsTranslator;
            // packed_bools bit 0 is face_dimming, which vanilla materials use.
            String renderMethod = materialEntry.renderMethod();
            String name = (entry.identifier() + " " + materialEntry.texture())
                    .toLowerCase(java.util.Locale.ROOT);
            if (name.contains("leaves") || name.contains("foliage")
                    || name.contains("fern") || name.contains("vine")
                    || name.contains("plant")) {
                // Leaf/plant models are single-sided planes in Hytale.
                // alpha_test_to_opaque is what vanilla leaves use: no backface
                // culling up close, and still rendered far away (plain
                // alpha_test/double_sided vanish beyond half render distance,
                // leaving bald trees).
                renderMethod = "alpha_test_to_opaque";
            }
            NbtMap material = NbtMap.builder()
                    .putFloat("ambient_occlusion", 1.0f)
                    .putByte("packed_bools", (byte) 1)
                    .putString("render_method", renderMethod)
                    .putString("texture", materialEntry.texture())
                    .build();
            materials.putCompound(face, material);
        });
        NbtMap materialInstances = NbtMap.builder()
                .putCompound("mappings", NbtMap.EMPTY)
                .putCompound("materials", materials.build())
                .build();
        NbtMap selectionBox = NbtMap.builder()
                .putBoolean("enabled", true)
                .putList("origin", NbtType.FLOAT, -8.0f, 0.0f, -8.0f)
                .putList("size", NbtType.FLOAT, 16.0f, 16.0f, 16.0f)
                .build();
        NbtMap fullBlockCollision = NbtMap.builder()
                .putFloat("minX", 0.0f)
                .putFloat("minY", 0.0f)
                .putFloat("minZ", 0.0f)
                .putFloat("maxX", 16.0f)
                .putFloat("maxY", 16.0f)
                .putFloat("maxZ", 16.0f)
                .build();
        NbtMap collisionBox = NbtMap.builder()
                .putBoolean("enabled", true)
                .putList("boxes", NbtType.COMPOUND, List.of(fullBlockCollision))
                .build();
        NbtMap components = NbtMap.builder()
                .putCompound("minecraft:geometry", geometry)
                .putCompound("minecraft:material_instances", materialInstances)
                .putCompound("minecraft:selection_box", selectionBox)
                .putCompound("minecraft:collision_box", collisionBox)
                .build();
        NbtMap menuCategory = NbtMap.builder()
                .putString("category", "construction")
                .putString("group", "")
                .putBoolean("is_hidden_in_commands", false)
                .build();
        NbtMap propertyData = NbtMap.builder()
                .putCompound("components", components)
                .putCompound("menu_category", menuCategory)
                .putInt("molangVersion", 1)
                .putList("permutations", NbtType.COMPOUND, List.of())
                .putList("properties", NbtType.COMPOUND, List.of())
                .putCompound("vanilla_block_data", NbtMap.builder().putInt("block_id", blockId).build())
                .build();
        return new BlockPropertyData(entry.identifier(), propertyData);
    }

    /**
     * FNV-1a 32 over the little-endian NBT compound
     * {@code {name: <identifier>, states: {}}}, matching the hash a Bedrock
     * client computes when hashed block network IDs are enabled.
     * Verified against a known value: minecraft:stone hashes to -2144268767.
     */
    private static int blockStateHash(String identifier, int yaw) {
        byte[] name = identifier.getBytes(StandardCharsets.UTF_8);
        byte[] stateName = "hydustryprotocol:rotation".getBytes(StandardCharsets.UTF_8);
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        bytes.write(10); bytes.write(0); bytes.write(0);
        bytes.write(8); bytes.write(4); bytes.write(0);
        bytes.writeBytes("name".getBytes(StandardCharsets.UTF_8));
        bytes.write(name.length & 0xff); bytes.write(name.length >>> 8);
        bytes.writeBytes(name);
        bytes.write(10); bytes.write(6); bytes.write(0);
        bytes.writeBytes("states".getBytes(StandardCharsets.UTF_8));
        bytes.write(3);
        bytes.write(stateName.length & 0xff); bytes.write(stateName.length >>> 8);
        bytes.writeBytes(stateName);
        bytes.write(yaw & 0xff); bytes.write(0); bytes.write(0); bytes.write(0);
        bytes.write(0);
        bytes.write(0);
        int hash = 0x811c9dc5;
        for (byte current : bytes.toByteArray()) {
            hash ^= current & 0xff;
            hash *= 0x01000193;
        }
        return hash;
    }

    private static int blockStateHash(String identifier) {
        if (identifier.equals("minecraft:unknown")) {
            return -2;
        }
        byte[] name = identifier.getBytes(StandardCharsets.UTF_8);
        // 10,0,0            root compound, empty name
        // 8,4,0,"name"      string tag "name"
        // <len:uint16 LE>   identifier
        // 10,6,0,"states"   compound tag "states"
        // 0                 end of states
        // 0                 end of root
        byte[] bytes = new byte[3 + 7 + 2 + name.length + 9 + 2];
        int offset = 0;
        bytes[offset++] = 10;
        bytes[offset++] = 0;
        bytes[offset++] = 0;
        bytes[offset++] = 8;
        bytes[offset++] = 4;
        bytes[offset++] = 0;
        for (byte current : "name".getBytes(StandardCharsets.UTF_8)) {
            bytes[offset++] = current;
        }
        bytes[offset++] = (byte) name.length;
        bytes[offset++] = (byte) (name.length >>> 8);
        for (byte current : name) {
            bytes[offset++] = current;
        }
        bytes[offset++] = 10;
        bytes[offset++] = 6;
        bytes[offset++] = 0;
        for (byte current : "states".getBytes(StandardCharsets.UTF_8)) {
            bytes[offset++] = current;
        }
        bytes[offset++] = 0;
        bytes[offset] = 0;

        int hash = 0x811c9dc5;
        for (byte current : bytes) {
            hash ^= current & 0xff;
            hash *= 0x01000193;
        }
        return hash;
    }

    private record BlockEntry(
            String hytaleName,
            String identifier,
            String geometry,
            Map<String, MaterialEntry> materials,
            int rotation,
            boolean rotatable
    ) {
    }

    private record MaterialEntry(
            String texture,
            String renderMethod
    ) {
    }

}
