package Hytale.Modification.hydustryprotocol.translators.Blocks;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.hypixel.hytale.logger.HytaleLogger;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockTypeTextures;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.CustomModelTexture;
import com.hypixel.hytale.protocol.DrawType;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class BlocksTranslator {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final String RESOURCE_PACK_NAME = "Hytale Items";
    private static final String BEHAVIOR_PACK_NAME = "Hytale Blocks";
    private static final String NAMESPACE = "hydustryprotocol";

    private BlocksTranslator() {
    }

    public static void initialize(Path resourcePacksDirectory, HytaleLogger logger) {
        Path resourcePackDirectory = resourcePacksDirectory.resolve(RESOURCE_PACK_NAME);
        Path behaviorPackDirectory = resourcePacksDirectory.resolve(BEHAVIOR_PACK_NAME);
        Path behaviorPackArchive = resourcePacksDirectory.resolve(BEHAVIOR_PACK_NAME + ".mcpack");
        try {
            if (Files.exists(behaviorPackDirectory)) {
                if (!Files.isDirectory(behaviorPackDirectory)
                        || !Files.isRegularFile(behaviorPackDirectory.resolve("hydustryprotocol_block_registry.json"))) {
                    throw new IOException("The existing Hytale Blocks folder is incomplete: " + behaviorPackDirectory);
                }
                if (!Files.isRegularFile(behaviorPackArchive)) {
                    throw new IOException(
                            "The Hytale Blocks folder has no matching .mcpack archive: " + behaviorPackArchive
                    );
                }
                logger.atInfo().log("Hytale Blocks already exists; skipping block translation");
                return;
            }
            if (Files.exists(behaviorPackArchive)) {
                throw new IOException(
                        "The Hytale Blocks .mcpack exists without its source folder: " + behaviorPackArchive
                );
            }
            if (!Files.isDirectory(resourcePackDirectory)) {
                throw new IOException("The Hytale Items resource pack is missing: " + resourcePackDirectory);
            }

            List<BlockMapping> mappings = collectMappings(resourcePackDirectory);
            if (mappings.isEmpty()) {
                throw new IOException("No Hytale block types had both a translated model and texture");
            }

            Files.createDirectories(resourcePacksDirectory);
            Path stagingDirectory = Files.createTempDirectory(resourcePacksDirectory, ".hytale-blocks-");
            Path stagingArchive = null;
            IOException failure = null;
            try {
                stagingArchive = Files.createTempFile(resourcePacksDirectory, ".hytale-blocks-", ".mcpack.tmp");
                writeBehaviorPack(stagingDirectory, mappings, resourcePackDirectory);
                createMcpack(stagingDirectory, stagingArchive);
                moveNew(stagingDirectory, behaviorPackDirectory);
                try {
                    moveNew(stagingArchive, behaviorPackArchive);
                } catch (IOException e) {
                    try {
                        deleteRecursively(behaviorPackDirectory);
                    } catch (IOException cleanupFailure) {
                        e.addSuppressed(cleanupFailure);
                    }
                    throw e;
                }
                logger.atInfo().log("Generated Hytale Blocks behavior pack with " + mappings.size()
                        + " translated block types; unmapped block types will appear as air");
            } catch (IOException e) {
                failure = e;
                throw e;
            } finally {
                try {
                    deleteRecursively(stagingDirectory);
                    if (stagingArchive != null) {
                        Files.deleteIfExists(stagingArchive);
                    }
                } catch (IOException cleanupFailure) {
                    if (failure != null) {
                        failure.addSuppressed(cleanupFailure);
                    } else {
                        throw cleanupFailure;
                    }
                }
            }
        } catch (IOException e) {
            logger.atSevere().log("Failed to generate Hytale Blocks behavior pack: " + e.getMessage());
            throw new IllegalStateException("Failed to generate Hytale Blocks behavior pack", e);
        }
    }

    private static List<BlockMapping> collectMappings(Path resourcePackDirectory) throws IOException {
        Path modelMapPath = resourcePackDirectory.resolve("hydustry_model_map.dat");
        Path terrainAtlasPath = resourcePackDirectory.resolve(Path.of("textures", "terrain_texture.json"));
        if (!Files.isRegularFile(modelMapPath) || !Files.isRegularFile(terrainAtlasPath)) {
            throw new IOException("Hytale Items is missing its model map or terrain texture atlas");
        }

        JsonObject modelMap = readJsonObject(modelMapPath);
        JsonArray modelEntries = modelMap.getAsJsonArray("models");
        if (modelEntries == null) {
            throw new IOException("Hytale model map has no models array: " + modelMapPath);
        }
        Map<ModelKey, JsonObject> models = new HashMap<>();
        for (JsonElement element : modelEntries) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject entry = element.getAsJsonObject();
            String source = string(entry, "source");
            String geometry = string(entry, "geometry");
            double scale = number(entry, "model_scale", 1.0);
            if (source != null && geometry != null && Double.isFinite(scale)) {
                models.put(new ModelKey(normalizeModelPath(source), scale), entry);
            }
        }

        JsonObject terrainAtlas = readJsonObject(terrainAtlasPath);
        JsonObject textureData = terrainAtlas.getAsJsonObject("texture_data");
        if (textureData == null) {
            throw new IOException("Hytale terrain texture atlas has no texture_data object");
        }
        Map<String, String> textureKeysByPath = new HashMap<>();
        Map<String, String> texturePathsByKey = new HashMap<>();
        for (Map.Entry<String, JsonElement> entry : textureData.entrySet()) {
            if (!entry.getValue().isJsonObject()) {
                continue;
            }
            String texturePath = string(entry.getValue().getAsJsonObject(), "textures");
            if (texturePath != null) {
                textureKeysByPath.putIfAbsent(normalizePackTexturePath(texturePath), entry.getKey());
                texturePathsByKey.put(entry.getKey(), texturePath);
            }
        }

        var assetMap = BlockType.getAssetMap();
        if (assetMap.getAssetCount() == 0) {
            throw new IOException("Hytale's BlockType asset registry is empty during block-pack generation");
        }

        List<BlockMapping> result = new ArrayList<>();
        Map<String, BlockMapping> uniqueIds = new TreeMap<>();
        Map<String, String> renderMethodsByTexture = new HashMap<>();
        for (BlockType blockType : assetMap.getAssetMap().values().stream()
                .sorted(Comparator.comparing(BlockType::getId))
                .toList()) {
            if (blockType.getId() == null) {
                continue;
            }

            String geometry;
            Map<String, String> textureKeys;
            java.util.Set<Integer> generatedRotations = java.util.Set.of();
            if (blockType.getDrawType() == DrawType.Cube) {
                geometry = "minecraft:geometry.full_block";
                textureKeys = findCubeTextureKeys(blockType, textureKeysByPath);
            } else {
                if (blockType.getCustomModel() == null || blockType.getCustomModel().isBlank()) {
                    continue;
                }
                String modelPath = normalizeModelPath(blockType.getCustomModel());
                JsonObject model = findModel(models, modelPath, blockType.getCustomModelScale());
                if (model == null) {
                    continue;
                }
                String textureKey = findTextureKey(blockType, textureKeysByPath);
                if (textureKey == null) {
                    textureKey = findItemTextureKey(model, textureData);
                }
                if (textureKey == null) {
                    continue;
                }
                geometry = string(model, "geometry");
                generatedRotations = generatedRotations(model, geometry, resourcePackDirectory);
                textureKeys = Map.of("*", textureKey);
            }

            if (textureKeys.isEmpty()) {
                continue;
            }
            Map<String, MaterialMapping> materials = new TreeMap<>();
            for (Map.Entry<String, String> texture : textureKeys.entrySet()) {
                String texturePath = texturePathsByKey.get(texture.getValue());
                String renderMethod = renderMethodsByTexture.get(texturePath);
                if (renderMethod == null) {
                    renderMethod = findRenderMethod(texturePath, resourcePackDirectory);
                    renderMethodsByTexture.put(texturePath, renderMethod);
                }
                materials.put(texture.getKey(), new MaterialMapping(texture.getValue(), renderMethod));
            }

            String pathId = normalizeIdentifier(blockType.getId());
            String identifier = NAMESPACE + ":" + pathId;
            int hytaleBlockId = assetMap.getIndex(blockType.getId());
            if (hytaleBlockId < 0) {
                continue;
            }
            BlockMapping mapping = new BlockMapping(
                    hytaleBlockId,
                    blockType.getId(),
                    identifier,
                    geometry,
                    Map.copyOf(materials),
                    0,
                    !generatedRotations.isEmpty()
            );
            BlockMapping previous = uniqueIds.putIfAbsent(identifier, mapping);
            if (previous != null) {
                throw new IOException("Multiple Hytale block types normalize to the same Bedrock ID: " + identifier);
            }
            result.add(mapping);
            // Only register variants whose pre-rotated geometry exists in
            // the resource pack. The BlockType API and the item JSON can
            // disagree on rotatability; a registered variant without its
            // geometry renders solid but invisible (geometry defaults to
            // minecraft:empty), while a missing variant falls back to the
            // unrotated block in BedrockBlockRegistry.
            if (!generatedRotations.isEmpty()) {
                for (int rotation : generatedRotations) {
                    result.add(new BlockMapping(
                            hytaleBlockId,
                            blockType.getId(),
                            identifier + "_r" + rotation,
                            geometry + "_r" + rotation,
                            Map.copyOf(materials),
                            rotation,
                            false
                    ));
                }
            }
        }
        result.sort(Comparator.comparing(BlockMapping::identifier));
        return List.copyOf(result);
    }

    private static java.util.Set<Integer> generatedRotations(
            JsonObject model, String geometry, Path resourcePackDirectory) {
        java.util.Set<Integer> rotations = new java.util.TreeSet<>();
        JsonElement rotationsElement = model.get("rotations");
        if (rotationsElement != null && rotationsElement.isJsonArray()) {
            for (JsonElement element : rotationsElement.getAsJsonArray()) {
                if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()) {
                    rotations.add(element.getAsInt());
                }
            }
            return rotations;
        }
        // Older resource packs have no rotations list in the model map;
        // fall back to checking which geometry files actually exist.
        if (geometry != null && geometry.startsWith("geometry.")) {
            Path blockModels = resourcePackDirectory.resolve(Path.of("models", "blocks"));
            String baseName = geometry.substring("geometry.".length());
            for (int rotation : new int[]{1, 2, 3, 8, 9, 10, 11}) {
                if (Files.isRegularFile(blockModels.resolve(baseName + "_r" + rotation + ".geo.json"))) {
                    rotations.add(rotation);
                }
            }
        }
        return rotations;
    }

    private static JsonObject findModel(Map<ModelKey, JsonObject> models, String source, float scale) {
        JsonObject exact = models.get(new ModelKey(source, scale));
        if (exact != null) {
            return exact;
        }
        return models.entrySet().stream()
                .filter(entry -> entry.getKey().source().equals(source)
                        && Math.abs(entry.getKey().scale() - scale) < 0.00001)
                .map(Map.Entry::getValue)
                .findFirst()
                .orElse(null);
    }

    private static String findTextureKey(BlockType blockType, Map<String, String> textureKeysByPath) {
        CustomModelTexture[] textures = blockType.getCustomModelTexture();
        if (textures == null) {
            return null;
        }
        for (CustomModelTexture texture : textures) {
            if (texture != null && texture.getTexture() != null) {
                String key = textureKeysByPath.get(normalizePackTexturePath(texture.getTexture()));
                if (key != null) {
                    return key;
                }
            }
        }
        return null;
    }

    private static Map<String, String> findCubeTextureKeys(
            BlockType blockType,
            Map<String, String> textureKeysByPath
    ) {
        BlockTypeTextures[] variants = blockType.getTextures();
        if (variants == null) {
            return Map.of();
        }

        Map<String, String> textures = new TreeMap<>();
        for (BlockTypeTextures variant : variants) {
            if (variant == null) {
                continue;
            }
            addCubeTexture(textures, "up", variant.getUp(), textureKeysByPath);
            addCubeTexture(textures, "down", variant.getDown(), textureKeysByPath);
            addCubeTexture(textures, "north", variant.getNorth(), textureKeysByPath);
            addCubeTexture(textures, "south", variant.getSouth(), textureKeysByPath);
            addCubeTexture(textures, "east", variant.getEast(), textureKeysByPath);
            addCubeTexture(textures, "west", variant.getWest(), textureKeysByPath);
        }
        if (textures.isEmpty()) {
            return Map.of();
        }

        String fallbackTexture = textures.values().iterator().next();
        for (String face : List.of("up", "down", "north", "south", "east", "west")) {
            textures.putIfAbsent(face, fallbackTexture);
        }
        return Map.copyOf(textures);
    }

    private static void addCubeTexture(
            Map<String, String> textures,
            String face,
            String texturePath,
            Map<String, String> textureKeysByPath
    ) {
        if (texturePath == null) {
            return;
        }
        String textureKey = textureKeysByPath.get(normalizePackTexturePath(texturePath));
        if (textureKey != null) {
            textures.putIfAbsent(face, textureKey);
        }
    }

    private static String findItemTextureKey(JsonObject model, JsonObject textureData) {
        JsonArray items = model.getAsJsonArray("items");
        if (items == null) {
            return null;
        }
        for (JsonElement item : items) {
            if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) {
                continue;
            }
            String prefix = "hydustryprotocol_" + item.getAsString().toLowerCase(Locale.ROOT) + "_";
            for (String key : textureData.keySet()) {
                if (key.startsWith(prefix)) {
                    return key;
                }
            }
        }
        return null;
    }

    private static String findRenderMethod(String atlasPath, Path resourcePackDirectory) throws IOException {
        if (atlasPath == null) {
            throw new IOException("A generated terrain texture entry has no path");
        }
        String path = atlasPath.replace('\\', '/') + ".png";
        Path textureFile = resourcePackDirectory.resolve(path).normalize();
        if (!textureFile.startsWith(resourcePackDirectory) || !Files.isRegularFile(textureFile)) {
            throw new IOException("Generated terrain texture is missing from Hytale Items: " + atlasPath);
        }
        BufferedImage image = ImageIO.read(textureFile.toFile());
        if (image == null) {
            throw new IOException("Generated terrain texture is not a readable image: " + textureFile);
        }
        if (!image.getColorModel().hasAlpha()) {
            return "opaque";
        }

        boolean hasTransparentPixel = false;
        boolean hasTranslucentPixel = false;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int alpha = image.getRGB(x, y) >>> 24;
                if (alpha == 0) {
                    hasTransparentPixel = true;
                } else if (alpha < 255) {
                    hasTranslucentPixel = true;
                }
            }
        }
        if (hasTranslucentPixel) {
            return "blend";
        }
        return hasTransparentPixel ? "alpha_test" : "opaque";
    }

    private static void writeBehaviorPack(
            Path directory,
            List<BlockMapping> mappings,
            Path resourcePackDirectory
    ) throws IOException {
        UUID packId = UUID.randomUUID();
        UUID moduleId = UUID.randomUUID();
        JsonObject resourceManifest = readJsonObject(resourcePackDirectory.resolve("manifest.json"));
        JsonObject resourceHeader = resourceManifest.getAsJsonObject("header");
        if (resourceHeader == null || !resourceHeader.has("uuid") || !resourceHeader.has("version")) {
            throw new IOException("Hytale Items manifest has an incomplete header");
        }

        JsonObject manifest = new JsonObject();
        manifest.addProperty("format_version", 2);
        JsonObject header = new JsonObject();
        header.addProperty("name", BEHAVIOR_PACK_NAME);
        header.addProperty("description", "Hytale block definitions for the Bedrock bridge");
        header.addProperty("uuid", packId.toString());
        header.add("version", version(1, 0, 0));
        header.add("min_engine_version", version(1, 21, 80));
        manifest.add("header", header);

        JsonObject module = new JsonObject();
        module.addProperty("description", "Registers translated Hytale blocks");
        module.addProperty("type", "data");
        module.addProperty("uuid", moduleId.toString());
        module.add("version", version(1, 0, 0));
        JsonArray modules = new JsonArray();
        modules.add(module);
        manifest.add("modules", modules);

        JsonObject dependency = new JsonObject();
        dependency.addProperty("uuid", resourceHeader.get("uuid").getAsString());
        dependency.add("version", resourceHeader.getAsJsonArray("version"));
        JsonArray dependencies = new JsonArray();
        dependencies.add(dependency);
        manifest.add("dependencies", dependencies);
        writeJson(directory.resolve("manifest.json"), manifest);

        Path blocksDirectory = directory.resolve("blocks");
        Files.createDirectories(blocksDirectory);
        for (BlockMapping mapping : mappings) {
            writeJson(blocksDirectory.resolve(
                            normalizeIdentifier(mapping.identifier().substring(
                                    mapping.identifier().indexOf(':') + 1)) + ".json"),
                    blockDefinition(mapping));
        }
        writeJson(directory.resolve("hydustryprotocol_block_registry.json"), registryData(mappings));
    }

    private static JsonObject blockDefinition(BlockMapping mapping) {
        JsonObject block = new JsonObject();
        block.addProperty("format_version", "1.21.80");
        JsonObject definition = new JsonObject();
        JsonObject description = new JsonObject();
        description.addProperty("identifier", mapping.identifier());
        definition.add("description", description);

        JsonObject components = new JsonObject();
        components.addProperty("minecraft:geometry", mapping.geometry());
        JsonObject materials = new JsonObject();
        mapping.materials().forEach((face, materialMapping) -> {
            JsonObject material = new JsonObject();
            material.addProperty("texture", materialMapping.texture());
            material.addProperty("render_method", materialMapping.renderMethod());
            materials.add(face, material);
        });
        components.add("minecraft:material_instances", materials);
        components.add("minecraft:collision_box", fullBlockBox());
        components.add("minecraft:selection_box", fullBlockBox());
        definition.add("components", components);
        block.add("minecraft:block", definition);
        return block;
    }

    private static JsonObject fullBlockBox() {
        JsonObject box = new JsonObject();
        JsonArray origin = new JsonArray();
        origin.add(-8);
        origin.add(0);
        origin.add(-8);
        JsonArray size = new JsonArray();
        size.add(16);
        size.add(16);
        size.add(16);
        box.add("origin", origin);
        box.add("size", size);
        return box;
    }

    private static JsonObject registryData(List<BlockMapping> mappings) {
        JsonObject registry = new JsonObject();
        registry.addProperty("format_version", 1);
        JsonArray entries = new JsonArray();
        for (BlockMapping mapping : mappings) {
            JsonObject entry = new JsonObject();
            entry.addProperty("hytale_id", mapping.hytaleBlockId());
            entry.addProperty("hytale_name", mapping.hytaleId());
            entry.addProperty("identifier", mapping.identifier());
            entry.addProperty("geometry", mapping.geometry());
            entry.addProperty("rotation", mapping.rotation());
            entry.addProperty("rotatable", mapping.rotatable());
            JsonObject materials = new JsonObject();
            mapping.materials().forEach((face, materialMapping) -> {
                JsonObject material = new JsonObject();
                material.addProperty("texture", materialMapping.texture());
                material.addProperty("render_method", materialMapping.renderMethod());
                materials.add(face, material);
            });
            entry.add("materials", materials);
            entries.add(entry);
        }
        registry.add("blocks", entries);
        return registry;
    }

    private static JsonObject readJsonObject(Path path) throws IOException {
        try (var reader = Files.newBufferedReader(path)) {
            JsonElement parsed = JsonParser.parseReader(reader);
            if (!parsed.isJsonObject()) {
                throw new IOException("Expected a JSON object in " + path);
            }
            return parsed.getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException("Could not parse JSON " + path, e);
        }
    }

    private static String string(JsonObject object, String key) {
        JsonElement element = object.get(key);
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()
                ? element.getAsString() : null;
    }

    private static double number(JsonObject object, String key, double fallback) {
        JsonElement element = object.get(key);
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()
                ? element.getAsDouble() : fallback;
    }

    private static String normalizeModelPath(String value) {
        String path = value.replace('\\', '/');
        if (path.startsWith("Common/")) {
            path = path.substring("Common/".length());
        }
        return path.toLowerCase(Locale.ROOT);
    }

    private static String normalizePackTexturePath(String value) {
        String path = value.replace('\\', '/');
        if (path.startsWith("Common/")) {
            path = path.substring("Common/".length());
        }
        path = path.replaceFirst("(?i)\\.png$", "");
        if (!path.startsWith("textures/hytale/")) {
            path = "textures/hytale/" + path;
        }
        return path.toLowerCase(Locale.ROOT);
    }

    private static String normalizeIdentifier(String value) {
        return value.replaceAll("[^A-Za-z0-9_.-]+", "_").toLowerCase(Locale.ROOT);
    }

    private static JsonArray version(int... values) {
        JsonArray version = new JsonArray();
        for (int value : values) {
            version.add(value);
        }
        return version;
    }

    private static void writeJson(Path path, JsonObject json) throws IOException {
        Files.createDirectories(path.getParent());
        try (var writer = Files.newBufferedWriter(path)) {
            GSON.toJson(json, writer);
            writer.write(System.lineSeparator());
        }
    }

    private static void createMcpack(Path packDirectory, Path archive) throws IOException {
        Path root = packDirectory.toAbsolutePath().normalize();
        try (OutputStream output = Files.newOutputStream(archive);
             ZipOutputStream zip = new ZipOutputStream(output);
             Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                zip.putNextEntry(new ZipEntry(root.relativize(file).toString().replace('\\', '/')));
                Files.copy(file, zip);
                zip.closeEntry();
            }
        }
    }

    private static void moveNew(Path source, Path destination) throws IOException {
        if (Files.exists(destination)) {
            throw new IOException("Refusing to overwrite existing generated content: " + destination);
        }
        try {
            Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, destination);
        }
    }

    private static void deleteRecursively(Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(directory)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private record ModelKey(String source, double scale) {
    }

    private record BlockMapping(
            int hytaleBlockId,
            String hytaleId,
            String identifier,
            String geometry,
            Map<String, MaterialMapping> materials,
            int rotation,
            boolean rotatable
    ) {
    }

    /**
     * Rotatable when RandomRotation, VariantRotation or FlipType is
     * non-default. Read reflectively so enum type changes do not break us.
     */
    private static boolean isRotatable(BlockType blockType) {
        return nonDefault(blockType, "getRandomRotation", "None")
                || nonDefault(blockType, "getVariantRotation", "None")
                || nonDefault(blockType, "getFlipType", "Symmetric");
    }

    private static java.util.Set<Integer> rotationVariants(
            BlockType blockType) {
        java.util.Set<Integer> variants = new java.util.TreeSet<>();
        if (isRotatable(blockType)) {
            variants.addAll(java.util.List.of(1, 2, 3, 8, 9, 10, 11));
        }
        return variants;
    }

    private static boolean nonDefault(BlockType blockType, String method, String defaultValue) {
        try {
            Object value = blockType.getClass().getMethod(method).invoke(blockType);
            return value != null && !String.valueOf(value).equalsIgnoreCase(defaultValue);
        } catch (ReflectiveOperationException e) {
            return false;
        }
    }

    private record MaterialMapping(
            String texture,
            String renderMethod
    ) {
    }
}
