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
import org.cloudburstmc.protocol.common.DefinitionRegistry;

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

public final class BedrockBlockRegistry implements DefinitionRegistry<BlockDefinition> {
    private static final HytaleLogger LOGGER = HytaleLogger.forEnclosingClass();
    private static final String REGISTRY_FILE = "hydustryprotocol_block_registry.json";
    private static final int CUSTOM_BLOCK_ID_START = 10_000;
    private static final Set<String> MATERIAL_FACES =
            Set.of("*", "up", "down", "north", "south", "east", "west");
    private static final Set<String> DIRECTIONAL_MATERIAL_FACES =
            Set.of("up", "down", "north", "south", "east", "west");

    private final Map<Integer, BlockDefinition> definitionsByHytaleId;
    private final Map<Integer, BlockDefinition> definitionsByRuntimeId;
    private final List<BlockPropertyData> blockProperties;
    private final BlockDefinition airDefinition;
    private static String shapeSummary = "shapes=unknown";

    private BedrockBlockRegistry(
            Map<Integer, BlockDefinition> definitionsByHytaleId,
            List<BlockPropertyData> blockProperties,
            BlockDefinition airDefinition
    ) {
        this.definitionsByHytaleId = Map.copyOf(definitionsByHytaleId);
        Map<Integer, BlockDefinition> byRuntimeId = new HashMap<>();
        for (BlockDefinition definition : definitionsByHytaleId.values()) {
            byRuntimeId.put(definition.getRuntimeId(), definition);
        }
        byRuntimeId.put(airDefinition.getRuntimeId(), airDefinition);
        this.definitionsByRuntimeId = Map.copyOf(byRuntimeId);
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
        Map<String, Set<String>> geometryBones = validatePackAssets(resourcePacksDirectory, entries);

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
            if (hasSubshapeGeometry(entry, geometryBones)) {
                for (int rotation : entry.rotations()) {
                    definitions.put((hytaleBlockId << 6) | rotation, new SimpleBlockDefinition(
                            entry.identifier(),
                            blockStateHash(entry.identifier(), rotation),
                            NbtMap.EMPTY
                    ));
                }
                definitions.putIfAbsent(hytaleBlockId << 6, new SimpleBlockDefinition(
                        entry.identifier(),
                        blockStateHash(entry.identifier(), 0),
                        NbtMap.EMPTY
                ));
            } else {
                definitions.put(hytaleBlockId << 6, new SimpleBlockDefinition(
                        entry.identifier(),
                        blockStateHash(entry.identifier()),
                        NbtMap.EMPTY
                ));
            }
            properties.add(createBlockProperty(entry, customBlockId++, geometryBones));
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

        shapeSummary = computeShapeSummary(entries);
        LOGGER.atInfo().log("Registered " + properties.size() + " Hytale custom blocks for Bedrock");
        LOGGER.atInfo().log("Voxel shape estimate: " + shapeSummary);
        // Diagnostic sample: the client silently renders unknown runtime
        // IDs as air, so log the exact hashes sent for the first rotatable
        // blocks to compare against what the client should compute.
        int sampled = 0;
        for (BlockEntry entry : entries) {
            if (!entry.rotatable() || entry.rotation() != 0 || sampled >= 5) {
                continue;
            }
            StringBuilder hashes = new StringBuilder();
            for (int yaw : new int[]{0, 1, 2, 3, 8, 9, 10, 11}) {
                hashes.append(" ").append(yaw).append("=")
                        .append(blockStateHash(entry.identifier(), yaw));
            }
            LOGGER.atInfo().log("Rotation state hashes for " + entry.identifier() + ":" + hashes);
            sampled++;
        }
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

    @Override
    public BlockDefinition getDefinition(int runtimeId) {
        return definitionsByRuntimeId.get(runtimeId);
    }

    @Override
    public boolean isRegistered(BlockDefinition definition) {
        return definition != null
                && definitionsByRuntimeId.containsKey(definition.getRuntimeId());
    }


    /**
     * The client never reports its shape registry back, so count what we
     * send: distinct collision box sets, distinct selection boxes and
     * culling shapes (empty by default, unit_cube for full_block), after
     * the same clamping createBlockProperty applies. Identical shapes
     * deduplicate in the client, so distinct signatures are the estimate
     * to compare against the 4,500 limit.
     */
    private static String computeShapeSummary(List<BlockEntry> entries) {
        java.util.Set<String> collision = new java.util.HashSet<>();
        java.util.Set<String> selection = new java.util.HashSet<>();
        java.util.Set<String> culling = new java.util.HashSet<>();
        for (BlockEntry entry : entries) {
            StringBuilder sig = new StringBuilder();
            for (double[] box : entry.hitbox()) {
                double minX = Math.max(0.0, Math.min(1.0, box[0]));
                double minY = Math.max(0.0, Math.min(1.5, box[1]));
                double minZ = Math.max(0.0, Math.min(1.0, box[2]));
                double maxX = Math.max(0.0, Math.min(1.0, box[3]));
                double maxY = Math.max(0.0, Math.min(1.5, box[4]));
                double maxZ = Math.max(0.0, Math.min(1.0, box[5]));
                if (maxX <= minX || maxY <= minY || maxZ <= minZ) {
                    continue;
                }
                sig.append(String.format(java.util.Locale.ROOT,
                        "[%.4f,%.4f,%.4f,%.4f,%.4f,%.4f]",
                        1.0 - maxX, minY, minZ, 1.0 - minX, maxY, maxZ));
            }
            collision.add(sig.length() == 0 ? "empty" : sig.toString());
            java.util.List<double[]> source = !entry.interactionHitbox().isEmpty()
                    ? entry.interactionHitbox() : entry.hitbox();
            if (source.isEmpty()) {
                selection.add("unit_cube");
            } else {
                double a = 1, b = 1, c = 1, d = 0, e = 0, f = 0;
                for (double[] box : source) {
                    a = Math.min(a, Math.max(0.0, Math.min(1.0, box[0])));
                    b = Math.min(b, Math.max(0.0, Math.min(1.0, box[1])));
                    c = Math.min(c, Math.max(0.0, Math.min(1.0, box[2])));
                    d = Math.max(d, Math.max(0.0, Math.min(1.0, box[3])));
                    e = Math.max(e, Math.max(0.0, Math.min(1.0, box[4])));
                    f = Math.max(f, Math.max(0.0, Math.min(1.0, box[5])));
                }
                selection.add(a <= 0 && b <= 0 && c <= 0 && d >= 1 && e >= 1 && f >= 1
                        ? "unit_cube"
                        : String.format(java.util.Locale.ROOT,
                                "[%.4f,%.4f,%.4f,%.4f,%.4f,%.4f]", a, b, c, d, e, f));
            }
            culling.add(entry.geometry().equals("minecraft:geometry.full_block")
                    ? "unit_cube" : "empty");
        }
        java.util.Set<String> all = new java.util.HashSet<>();
        all.addAll(collision);
        all.addAll(selection);
        all.addAll(culling);
        return "shapes~" + all.size() + "/4500 (collision=" + collision.size()
                + " selection=" + selection.size() + " culling=" + culling.size() + ")";
    }

    public String describe(int hytaleBlockId, int rotation) {
        BlockDefinition definition = get(hytaleBlockId, rotation);
        if (definition == null) {
            return "hytaleId=" + hytaleBlockId + " rotation=" + rotation + " definition=NONE";
        }
        return "hytaleId=" + hytaleBlockId + " rotation=" + rotation
                + " bedrock=" + (definition instanceof SimpleBlockDefinition simple
                        ? simple.getIdentifier() : "?")
                + " runtimeId=" + definition.getRuntimeId()
                + " exactRotation=" + hasExactRotation(hytaleBlockId, rotation)
                + " " + shapeSummary;
    }

    public boolean hasExactRotation(int hytaleBlockId, int rotation) {
        return definitionsByHytaleId.containsKey((hytaleBlockId << 6) | (rotation & 63));
    }

    public BlockDefinition air() {
        return airDefinition;
    }

    public List<BlockPropertyData> blockProperties() {
        return blockProperties;
    }

    // The client renders a block whose geometry or material texture is
    // missing from the resource pack as the "?" block, without logging
    // which one. Cross-check the registry against the pack on startup.
    private static Map<String, Set<String>> validatePackAssets(Path resourcePacksDirectory, List<BlockEntry> entries) {
        Map<String, Set<String>> geometryBones = new HashMap<>();
        Path itemsPack = resourcePacksDirectory.resolve("Hytale Items");
        Set<String> geometryIds = new HashSet<>();
        Map<String, String> geometryStats = new HashMap<>();
        Path models = itemsPack.resolve(Path.of("models", "blocks"));
        if (Files.isDirectory(models)) {
            try (var stream = Files.list(models)) {
                for (Path file : stream.filter(f -> f.getFileName().toString().endsWith(".geo.json")).toList()) {
                    try {
                        JsonObject root = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
                        JsonArray geometries = root.getAsJsonArray("minecraft:geometry");
                        if (geometries != null) {
                            for (JsonElement element : geometries) {
                                JsonObject description = element.getAsJsonObject()
                                        .getAsJsonObject("description");
                                if (description != null && description.has("identifier")) {
                                    String geometryId = description.get("identifier").getAsString();
                                    geometryIds.add(geometryId);
                                    JsonArray bones = element.getAsJsonObject().getAsJsonArray("bones");
                                    Set<String> boneNames = new HashSet<>();
                                    if (bones != null) {
                                        for (JsonElement bone : bones) {
                                            JsonObject boneObject = bone.getAsJsonObject();
                                            if (boneObject.has("name")) {
                                                boneNames.add(boneObject.get("name").getAsString());
                                            }
                                        }
                                    }
                                    geometryBones.put(geometryId, boneNames);
                                    int boneCount = bones == null ? 0 : bones.size();
                                    int cubeCount = 0;
                                    if (bones != null) {
                                        for (JsonElement bone : bones) {
                                            JsonArray cubes = bone.getAsJsonObject().getAsJsonArray("cubes");
                                            cubeCount += cubes == null ? 0 : cubes.size();
                                        }
                                    }
                                    geometryStats.put(geometryId, "file=" + file.getFileName()
                                            + " bones=" + boneCount
                                            + " cubes=" + cubeCount
                                            + " bounds=" + description.get("visible_bounds_width")
                                            + "x" + description.get("visible_bounds_height"));
                                }
                            }
                        }
                    } catch (RuntimeException | IOException ignored) {
                        // Unparseable geometry files are reported by the client.
                    }
                }
            } catch (IOException ignored) {
            }
        }
        Set<String> textureKeys = new HashSet<>();
        Map<String, String> texturePaths = new HashMap<>();
        Path terrain = itemsPack.resolve(Path.of("textures", "terrain_texture.json"));
        if (Files.isRegularFile(terrain)) {
            try {
                JsonObject root = JsonParser.parseString(Files.readString(terrain)).getAsJsonObject();
                JsonObject data = root.getAsJsonObject("texture_data");
                if (data != null) {
                    textureKeys.addAll(data.keySet());
                    for (Map.Entry<String, JsonElement> tex : data.entrySet()) {
                        JsonObject texObj = tex.getValue().getAsJsonObject();
                        if (texObj != null && texObj.has("textures")) {
                            JsonElement textures = texObj.get("textures");
                            if (textures.isJsonPrimitive()) {
                                texturePaths.put(tex.getKey(), textures.getAsString());
                            } else if (textures.isJsonArray() && !textures.getAsJsonArray().isEmpty()) {
                                JsonElement first = textures.getAsJsonArray().get(0);
                                texturePaths.put(tex.getKey(), first.isJsonPrimitive()
                                        ? first.getAsString()
                                        : first.getAsJsonObject().get("path").getAsString());
                            }
                        }
                    }
                }
            } catch (RuntimeException | IOException ignored) {
            }
        }
        int missingGeometry = 0;
        int missingTexture = 0;
        for (BlockEntry entry : entries) {
            if (!geometryIds.contains(entry.geometry())
                    && !"minecraft:geometry.full_block".equals(entry.geometry())) {
                if (missingGeometry < 20) {
                    LOGGER.atWarning().log("Block " + entry.identifier()
                            + " references missing geometry " + entry.geometry());
                }
                missingGeometry++;
            }
            for (MaterialEntry material : entry.materials().values()) {
                if (!textureKeys.isEmpty() && !textureKeys.contains(material.texture())) {
                    if (missingTexture < 20) {
                        LOGGER.atWarning().log("Block " + entry.identifier()
                                + " references missing texture " + material.texture());
                    }
                    missingTexture++;
                    break;
                }
            }
        }
        for (BlockEntry entry : entries) {
            if (entry.identifier().contains("fern") || entry.identifier().contains("bush")) {
                LOGGER.atInfo().log("Fern entry " + entry.identifier()
                        + " geometry=" + entry.geometry()
                        + " (" + geometryStats.get(entry.geometry()) + ")"
                        + " materials=" + entry.materials()
                        + " rotatable=" + entry.rotatable()
                        + " textureFiles=" + entry.materials().values().stream()
                                .map(m -> {
                                    String path = texturePaths.get(m.texture());
                                    if (path == null) {
                                        return m.texture() + " -> NO PATH";
                                    }
                                    Path file = itemsPack.resolve(path + ".png");
                                    return path + ".png exists=" + Files.isRegularFile(file)
                                            + (Files.isRegularFile(file)
                                                    ? " bytes=" + file.toFile().length() : "");
                                })
                                .toList());
            }
        }
        Map<String, Integer> identifierCounts = new HashMap<>();
        for (BlockEntry entry : entries) {
            identifierCounts.merge(entry.identifier(), 1, Integer::sum);
        }
        long duplicateIdentifiers = identifierCounts.values().stream()
                .filter(count -> count > 1).count();
        identifierCounts.forEach((identifier, count) -> {
            if (count > 1 && identifier.contains("fern")) {
                LOGGER.atWarning().log("Duplicate block identifier x" + count + ": " + identifier);
            }
        });
        LOGGER.atInfo().log("Pack validation: " + entries.size() + " entries, "
                + duplicateIdentifiers + " duplicate identifier(s), "
                + geometryIds.size() + " geometries, "
                + textureKeys.size() + " textures, " + missingGeometry
                + " block(s) with missing geometry, " + missingTexture
                + " block(s) with missing texture");
        return geometryBones;
    }

    /**
     * Rotation states are only declared when the grouped geometry is
     * really in the pack with a subshape_rot_N bone for every declared
     * rotation. Otherwise the client finalizes all 64 yaw/pitch/roll
     * combinations and logs an invalid bone / missing geometry error
     * for each one; a plain unrotated block is the safe fallback.
     */
    private static boolean hasSubshapeGeometry(BlockEntry entry, Map<String, Set<String>> geometryBones) {
        if (!entry.rotatable() || entry.rotations().isEmpty()) {
            return false;
        }
        Set<String> bones = geometryBones.get(entry.geometry());
        if (bones == null || !bones.contains("subshape_rot_0")) {
            return false;
        }
        for (int rotation : entry.rotations()) {
            if (!bones.contains("subshape_rot_" + rotation)) {
                return false;
            }
        }
        return true;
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
                java.util.List<Integer> rotations = new java.util.ArrayList<>();
                JsonArray rotationsArray = block.getAsJsonArray("rotations");
                if (rotationsArray != null) {
                    for (JsonElement Aux : rotationsArray) {
                        rotations.add(Aux.getAsInt());
                    }
                }
                if (rotations.isEmpty()) {
                    rotations = rotatable
                            ? java.util.List.of(0, 1, 2, 3) : java.util.List.of(0);
                }
                java.util.List<double[]> hitbox = new java.util.ArrayList<>();
                JsonArray hitboxArray = block.getAsJsonArray("hitbox");
                if (hitboxArray != null) {
                    for (JsonElement Aux : hitboxArray) {
                        JsonArray values = Aux.getAsJsonArray();
                        double[] box = new double[6];
                        for (int i = 0; i < 6; i++) {
                            box[i] = values.get(i).getAsDouble();
                        }
                        hitbox.add(box);
                    }
                }
                java.util.List<double[]> interactionHitbox = new java.util.ArrayList<>();
                JsonArray interactionArray = block.getAsJsonArray("interaction_hitbox");
                if (interactionArray != null) {
                    for (JsonElement Aux : interactionArray) {
                        JsonArray values = Aux.getAsJsonArray();
                        double[] box = new double[6];
                        for (int i = 0; i < 6; i++) {
                            box[i] = values.get(i).getAsDouble();
                        }
                        interactionHitbox.add(box);
                    }
                }
                entries.add(new BlockEntry(hytaleName, identifier, geometry, materials,
                        rotation, rotatable, java.util.List.copyOf(rotations),
                        java.util.List.copyOf(hitbox),
                        java.util.List.copyOf(interactionHitbox)));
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

    // Diagnostic: these two render as "?" under the state+transformation
    // model. Registering them without the rotation property isolates
    // whether the property/permutations are what the client rejects.
    private static boolean isRotatable(BlockEntry entry) {
        return entry.rotatable();
    }

    private static boolean isDiagnosticBlock(BlockEntry entry) {
        return entry.identifier().equals("hydustryprotocol:plant_fern_winter")
                || entry.identifier().equals("hydustryprotocol:plant_bush");
    }


    /**
     * Visibility names only the subshape_rot_N root bones: naming the
     * child cube bones made the client log every one of them as an
     * invalid bone_visibilities bone (2026-12-30 ContentLog: millions
     * of invalid child bones, zero invalid roots). Each root carries a
     * Molang expression against the yaw/pitch/roll states, evaluated in
     * the base geometry component. Grouped geometries carry at most 64
     * roots, which is also the bone_visibility entry limit.
     */
    // Network form of a bone_visibility entry: not a bare string (that is
    // the behavior-pack JSON form). On the wire each bone maps to a
    // compound {expression, version}, version being the Molang dialect
    // (9 = query.block_state is the real name). Bare strings are ignored
    // by the client, leaving every bone at its default: visible.
    private static NbtMap visibilityExpression(String expression) {
        return NbtMap.builder()
                .putString("expression", expression)
                .putShort("version", (short) 9)
                .build();
    }

    private static NbtMap rotationVisibility(BlockEntry entry, Map<String, Set<String>> geometryBones) {
        NbtMapBuilder visibility = NbtMap.builder();
        for (String bone : geometryBones.getOrDefault(entry.geometry(), Set.of())) {
            java.util.regex.Matcher matcher = java.util.regex.Pattern
                    .compile("^subshape_rot_(\\d+)$").matcher(bone);
            if (matcher.find()) {
                int rotation = Integer.parseInt(matcher.group(1));
                int yaw = rotation & 3;
                int pitch = (rotation >> 2) & 3;
                int roll = (rotation >> 4) & 3;
                visibility.putCompound(bone, visibilityExpression(
                        "query.block_state('hydustryprotocol:yaw') == " + yaw
                                + " && query.block_state('hydustryprotocol:pitch') == " + pitch
                                + " && query.block_state('hydustryprotocol:roll') == " + roll
                                ));
            }
        }
        return visibility.build();
    }


    private static NbtMap offVisibility(BlockEntry entry, int visible) {
        NbtMapBuilder visibility = NbtMap.builder();
        java.util.Set<Integer> all = new java.util.TreeSet<>(entry.rotations());
        all.add(0);
        for (int other : all) {
            visibility.putCompound("subshape_rot_" + other, visibilityExpression("0")); // DIAGNOSTIC: all roots off
        }
        return NbtMap.builder()
                .putString("identifier", entry.geometry())
                .putString("culling_shape", "minecraft:empty")
                .putCompound("bone_visibility", visibility.build())
                .build();
    }

    private static BlockPropertyData createBlockProperty(BlockEntry entry, int blockId, Map<String, Set<String>> geometryBones) {
        // Explicit empty culling shape: with ~5,543 geometries the client
        // was finalizing late blocks with an invalid voxel shape handle
        // for minecraft:geometry even though collision/selection only
        // estimate ~742 distinct shapes, so the geometry component was
        // spending registry entries on its own. Pinning culling to the
        // built-in empty shape should stop that; full_block keeps its
        // automatic unit_cube.
        NbtMap geometry;
        if (entry.geometry().equals("minecraft:geometry.full_block")) {
            geometry = NbtMap.builder().putString("identifier", entry.geometry()).build();
        } else if (hasSubshapeGeometry(entry, geometryBones)) {
            // All bones are visible by default: only turn OFF the
            // rotation roots we do not need, never turn the needed
            // one on.
            NbtMapBuilder visibility = NbtMap.builder();
            java.util.Set<Integer> allBase = new java.util.TreeSet<>(entry.rotations());
            allBase.add(0);
            for (int other : allBase) {
                visibility.putCompound("subshape_rot_" + other, visibilityExpression("0")); // DIAGNOSTIC: all roots off
            }
            geometry = NbtMap.builder()
                    .putString("identifier", entry.geometry())
                    .putString("culling_shape", "minecraft:empty")
                    .putCompound("bone_visibility", visibility.build())
                    .build();
        } else {
            geometry = NbtMap.builder()
                    .putString("identifier", entry.geometry())
                    .putString("culling_shape", "minecraft:empty")
                    .build();
        }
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
        // Collision comes only from HitboxType: no HitboxType means no
        // collision at all (explicitly disabled, one shared empty shape),
        // never the vanilla full cube. Selection/interaction prefers
        // InteractionHitboxType, falls back to HitboxType, and only when
        // neither exists uses the vanilla full-cube default (omitted, so
        // it deduplicates instead of spending a shape). Minecraft does
        // not rotate these boxes for us: pre-rotated _rN variants carry
        // boxes already rotated by BlocksTranslator, stairs included.
        // Network NBT format verified against Geyser: collision "boxes"
        // is a LIST of {minX..maxZ}; selection is {enabled, origin, size}.
        // From protocol 26.60 collision X is mirrored by the client, so
        // it is sent pre-mirrored. Boxes are clamped to the cell
        // (collision Y up to 1.5) because many Hytale hitboxes exceed it.
        NbtMapBuilder componentsBuilder = NbtMap.builder()
                .putCompound("minecraft:geometry", geometry)
                .putCompound("minecraft:material_instances", materialInstances);
        java.util.List<NbtMap> collisionBoxes = new java.util.ArrayList<>();
        for (double[] box : entry.hitbox()) {
            double minX = Math.max(0.0, Math.min(1.0, box[0]));
            double minY = Math.max(0.0, Math.min(1.5, box[1]));
            double minZ = Math.max(0.0, Math.min(1.0, box[2]));
            double maxX = Math.max(0.0, Math.min(1.0, box[3]));
            double maxY = Math.max(0.0, Math.min(1.5, box[4]));
            double maxZ = Math.max(0.0, Math.min(1.0, box[5]));
            if (maxX <= minX || maxY <= minY || maxZ <= minZ) {
                continue;
            }
            collisionBoxes.add(NbtMap.builder()
                    .putFloat("minX", (float) ((1.0 - maxX) * 16))
                    .putFloat("minY", (float) (minY * 16))
                    .putFloat("minZ", (float) (minZ * 16))
                    .putFloat("maxX", (float) ((1.0 - minX) * 16))
                    .putFloat("maxY", (float) (maxY * 16))
                    .putFloat("maxZ", (float) (maxZ * 16))
                    .build());
        }
        if (collisionBoxes.isEmpty()) {
            componentsBuilder.putCompound("minecraft:collision_box", NbtMap.builder()
                    .putBoolean("enabled", false)
                    .putList("boxes", NbtType.COMPOUND, java.util.List.of())
                    .build());
        } else {
            componentsBuilder.putCompound("minecraft:collision_box", NbtMap.builder()
                    .putBoolean("enabled", true)
                    .putList("boxes", NbtType.COMPOUND, collisionBoxes)
                    .build());
        }
        java.util.List<double[]> selectionSource = !entry.interactionHitbox().isEmpty()
                ? entry.interactionHitbox() : entry.hitbox();
        if (!selectionSource.isEmpty()) {
            double selMinX = 1.0, selMinY = 1.0, selMinZ = 1.0;
            double selMaxX = 0.0, selMaxY = 0.0, selMaxZ = 0.0;
            for (double[] box : selectionSource) {
                selMinX = Math.min(selMinX, Math.max(0.0, Math.min(1.0, box[0])));
                selMinY = Math.min(selMinY, Math.max(0.0, Math.min(1.0, box[1])));
                selMinZ = Math.min(selMinZ, Math.max(0.0, Math.min(1.0, box[2])));
                selMaxX = Math.max(selMaxX, Math.max(0.0, Math.min(1.0, box[3])));
                selMaxY = Math.max(selMaxY, Math.max(0.0, Math.min(1.0, box[4])));
                selMaxZ = Math.max(selMaxZ, Math.max(0.0, Math.min(1.0, box[5])));
            }
            boolean fullCube = selMinX <= 0.0 && selMinY <= 0.0 && selMinZ <= 0.0
                    && selMaxX >= 1.0 && selMaxY >= 1.0 && selMaxZ >= 1.0;
            if (!fullCube && selMaxX > selMinX && selMaxY > selMinY && selMaxZ > selMinZ) {
                componentsBuilder.putCompound("minecraft:selection_box", NbtMap.builder()
                        .putBoolean("enabled", true)
                        .putList("origin", NbtType.FLOAT,
                                (float) (selMinX * 16 - 8), (float) (selMinY * 16),
                                (float) (selMinZ * 16 - 8))
                        .putList("size", NbtType.FLOAT,
                                (float) ((selMaxX - selMinX) * 16),
                                (float) ((selMaxY - selMinY) * 16),
                                (float) ((selMaxZ - selMinZ) * 16))
                        .build());
            }
        }
        NbtMap components = componentsBuilder.build();
        NbtMap menuCategory = NbtMap.builder()
                .putString("category", "construction")
                .putString("group", "")
                .putBoolean("is_hidden_in_commands", false)
                .build();
        java.util.List<NbtMap> permutations = new java.util.ArrayList<>();
        java.util.List<NbtMap> blockProperties = new java.util.ArrayList<>();
        if (hasSubshapeGeometry(entry, geometryBones)) {
            // One state holds at most 16 values, so rotation 0-63
            // cannot be a single enum (437 blocks logged state bits
            // out of range). Split it into yaw/pitch/roll, 0-3 each.
            for (String axis : new String[]{"yaw", "pitch", "roll"}) {
                blockProperties.add(NbtMap.builder()
                        .putString("name", "hydustryprotocol:" + axis)
                        .putList("enum", NbtType.INT, java.util.List.of(0, 1, 2, 3))
                        .build());
            }
            // Each rotation is its own geometry file; the permutation
            // selects it. No bone_visibility: child-bone cubes could
            // not be hidden that way.
            for (int rotation : entry.rotations()) {
                if (rotation == 0) {
                    continue;
                }
                int yaw = rotation & 3;
                int pitch = (rotation >> 2) & 3;
                int roll = (rotation >> 4) & 3;
                permutations.add(NbtMap.builder()
                        .putString("condition",
                                "query.block_state('hydustryprotocol:yaw') == " + yaw
                                        + " && query.block_state('hydustryprotocol:pitch') == " + pitch
                                        + " && query.block_state('hydustryprotocol:roll') == " + roll)
                        .putCompound("components", NbtMap.builder()
                                .putCompound("minecraft:geometry", offVisibility(entry, rotation))
                                .build())
                        .build());
            }
            // No permutations: the base geometry component already
            // carries the bone_visibility Molang per subshape root.
            // A permutation redeclaring minecraft:geometry without
            // bone_visibility replaces that component wholesale for
            // every non-zero rotation, which drew all variants at
            // once again. The properties alone define the state space.
        }
        NbtMap propertyData = NbtMap.builder()
                .putCompound("components", components)
                .putCompound("menu_category", menuCategory)
                .putInt("molangVersion", 1)
                .putList("permutations", NbtType.COMPOUND, permutations)
                .putList("properties", NbtType.COMPOUND, blockProperties)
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
    private static int blockStateHash(String identifier, int rotation) {
        byte[] name = identifier.getBytes(StandardCharsets.UTF_8);
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        bytes.write(10); bytes.write(0); bytes.write(0);
        bytes.write(8); bytes.write(4); bytes.write(0);
        bytes.writeBytes("name".getBytes(StandardCharsets.UTF_8));
        bytes.write(name.length & 0xff); bytes.write(name.length >>> 8);
        bytes.writeBytes(name);
        bytes.write(10); bytes.write(6); bytes.write(0);
        bytes.writeBytes("states".getBytes(StandardCharsets.UTF_8));
        // States in alphabetical order: pitch, roll, yaw.
        writeIntState(bytes, "hydustryprotocol:pitch", (rotation >> 2) & 3);
        writeIntState(bytes, "hydustryprotocol:roll", (rotation >> 4) & 3);
        writeIntState(bytes, "hydustryprotocol:yaw", rotation & 3);
        bytes.write(0);
        bytes.write(0);
        int hash = 0x811c9dc5;
        for (byte current : bytes.toByteArray()) {
            hash ^= current & 0xff;
            hash *= 0x01000193;
        }
        return hash;
    }

    private static void writeIntState(java.io.ByteArrayOutputStream bytes, String state, int value) {
        byte[] stateName = state.getBytes(StandardCharsets.UTF_8);
        bytes.write(3);
        bytes.write(stateName.length & 0xff); bytes.write(stateName.length >>> 8);
        bytes.writeBytes(stateName);
        bytes.write(value & 0xff); bytes.write(0); bytes.write(0); bytes.write(0);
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
            boolean rotatable,
            java.util.List<Integer> rotations,
            java.util.List<double[]> hitbox,
            java.util.List<double[]> interactionHitbox
    ) {
    }

    private record MaterialEntry(
            String texture,
            String renderMethod
    ) {
    }

}
