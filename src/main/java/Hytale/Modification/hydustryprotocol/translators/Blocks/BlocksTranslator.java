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

            List<BlockMapping> mappings = collectMappings(resourcePackDirectory, logger);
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

    private static List<BlockMapping> collectMappings(
            Path resourcePackDirectory, HytaleLogger logger) throws IOException {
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

        Map<String, JsonObject> itemsById = loadItemJsons(resourcePackDirectory);
        if (itemsById.isEmpty()) {
            logger.atWarning().log("No item JSONs loaded from "
                    + serverAssetsDirectory(resourcePackDirectory)
                    + "; Parent inheritance for rotation/hitbox is OFF");
        } else {
            logger.atInfo().log("Loaded " + itemsById.size()
                    + " item JSON(s) for Parent inheritance");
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
                    isRotatable(blockType)
                            && !geometry.equals("minecraft:geometry.full_block"),
                    geometry.equals("minecraft:geometry.full_block")
                            ? java.util.List.of(0)
                            : rotationSet(blockType, resolvedBlockTypeJson(blockType.getId(), itemsById)),
                    hitboxBoxes(blockType, resourcePackDirectory,
                            resolvedBlockTypeJson(blockType.getId(), itemsById), "HitboxType"),
                    hitboxBoxes(blockType, resourcePackDirectory,
                            resolvedBlockTypeJson(blockType.getId(), itemsById), "InteractionHitboxType")
            );
            BlockMapping previous = uniqueIds.putIfAbsent(identifier, mapping);
            if (previous != null) {
                throw new IOException("Multiple Hytale block types normalize to the same Bedrock ID: " + identifier);
            }
            result.add(mapping);
            // One definition per block: rotation is a state whose
            // permutation carries the exact transformation (subshape
            // rotation), instead of a separate _rN block per rotation.
            // 38k variant definitions overflowed the client's 4,500
            // voxel shape registry; one shape per block stays under it.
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
            // Trust the map only where the geometry file is really on
            // disk: a rotations entry without its _rN file registers a
            // block whose geometry reference the client cannot resolve.
            if (geometry != null && geometry.startsWith("geometry.")) {
                Path blockModels = resourcePackDirectory.resolve(Path.of("models", "blocks"));
                String baseName = geometry.substring("geometry.".length());
                rotations.removeIf(rotation -> !Files.isRegularFile(
                        blockModels.resolve(baseName + "_r" + rotation + ".geo.json")));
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
        JsonObject geometryComponent = new JsonObject();
        geometryComponent.addProperty("identifier", mapping.geometry());
        if (!mapping.geometry().equals("minecraft:geometry.full_block")) {
            geometryComponent.addProperty("culling_shape", "minecraft:empty");
        }
        components.add("minecraft:geometry", geometryComponent);
        JsonObject materials = new JsonObject();
        mapping.materials().forEach((face, materialMapping) -> {
            JsonObject material = new JsonObject();
            material.addProperty("texture", materialMapping.texture());
            material.addProperty("render_method", materialMapping.renderMethod());
            materials.add(face, material);
        });
        components.add("minecraft:material_instances", materials);
        components.add("minecraft:collision_box", behaviorBox(mapping.hitbox(), true));
        JsonArray selectionSource = mapping.interactionHitbox() != null
                ? mapping.interactionHitbox() : mapping.hitbox();
        components.add("minecraft:selection_box", behaviorBox(selectionSource, false));
        definition.add("components", components);
        block.add("minecraft:block", definition);
        return block;
    }


    /** Behavior-pack box: union of the hitbox boxes, or disabled/full. */
    private static JsonObject behaviorBox(JsonArray hitbox, boolean collision) {
        JsonObject box = new JsonObject();
        if (hitbox == null || hitbox.isEmpty()) {
            if (collision) {
                box.addProperty("enabled", false);
                return box;
            }
            return fullBlockBox();
        }
        double minX = 1, minY = 1, minZ = 1, maxX = 0, maxY = 0, maxZ = 0;
        for (JsonElement element : hitbox) {
            JsonArray v = element.getAsJsonArray();
            minX = Math.min(minX, Math.max(0, Math.min(1, v.get(0).getAsDouble())));
            minY = Math.min(minY, Math.max(0, Math.min(1, v.get(1).getAsDouble())));
            minZ = Math.min(minZ, Math.max(0, Math.min(1, v.get(2).getAsDouble())));
            maxX = Math.max(maxX, Math.max(0, Math.min(1, v.get(3).getAsDouble())));
            maxY = Math.max(maxY, Math.max(0, Math.min(1, v.get(4).getAsDouble())));
            maxZ = Math.max(maxZ, Math.max(0, Math.min(1, v.get(5).getAsDouble())));
        }
        JsonArray origin = new JsonArray();
        origin.add((minX - 0.5) * 16);
        origin.add(minY * 16);
        origin.add((minZ - 0.5) * 16);
        JsonArray size = new JsonArray();
        size.add((maxX - minX) * 16);
        size.add((maxY - minY) * 16);
        size.add((maxZ - minZ) * 16);
        box.add("origin", origin);
        box.add("size", size);
        return box;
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
            JsonArray rotations = new JsonArray();
            mapping.rotations().forEach(rotations::add);
            entry.add("rotations", rotations);
            if (mapping.hitbox() != null) {
                entry.add("hitbox", mapping.hitbox());
            }
            if (mapping.interactionHitbox() != null) {
                entry.add("interaction_hitbox", mapping.interactionHitbox());
            }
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
            boolean rotatable,
            java.util.List<Integer> rotations,
            JsonArray hitbox,
            JsonArray interactionHitbox
    ) {
    }

    private static final Map<String, JsonArray> HITBOX_CACHE = new HashMap<>();

    private static Map<String, Path> HITBOX_FILES;

    private static double coord(JsonObject point, String axis) {
        JsonElement value = point == null ? null : point.get(axis);
        return value == null || !value.isJsonPrimitive() ? 0.0 : value.getAsDouble();
    }

    /**
     * HitboxType references one of ~258 shared hitbox definitions
     * (Boxes with Min/Max in block units). Every block pointing at the
     * same hitbox shares the same voxel shape in the client registry,
     * which is what keeps us under the 4,500 shape limit.
     */
    private static JsonArray hitboxBoxes(BlockType blockType, Path resourcePackDirectory, JsonObject json, String field) {
        String hitboxType = null;
        try {
            Object value = blockType.getClass().getMethod("get" + field).invoke(blockType);
            hitboxType = value == null ? null : String.valueOf(value);
        } catch (ReflectiveOperationException ignored) {
        }
        if ((hitboxType == null || hitboxType.isBlank()) && json != null
                && json.has(field) && json.get(field).isJsonPrimitive()) {
            hitboxType = json.get(field).getAsString();
        }
        if (hitboxType == null || hitboxType.isBlank()) {
            return null;
        }
        if (HITBOX_CACHE.containsKey(hitboxType)) {
            return HITBOX_CACHE.get(hitboxType);
        }
        JsonArray boxes = null;
        Path serverAssets = serverAssetsDirectory(resourcePackDirectory);
        if (serverAssets != null && Files.isDirectory(serverAssets)) {
            try {
                // HitboxType is only a name; the file lives in a subfolder
                // the block does not name. Index every hitbox file once by
                // file name (258 names, all unique) instead of walking the
                // whole extracted assets tree per hitbox type.
                if (HITBOX_FILES == null) {
                    HITBOX_FILES = new HashMap<>();
                    try (Stream<Path> files = Files.walk(serverAssets)) {
                        files.filter(Files::isRegularFile)
                                .filter(f -> f.toString().toLowerCase(Locale.ROOT).contains("hitbox"))
                                .forEach(f -> HITBOX_FILES.putIfAbsent(
                                        f.getFileName().toString().toLowerCase(Locale.ROOT), f));
                    }
                }
                Path file = HITBOX_FILES.get(hitboxType.toLowerCase(Locale.ROOT) + ".json");
                if (file != null) {
                    JsonObject root = readJsonObject(file);
                    JsonArray raw = root.getAsJsonArray("Boxes");
                    if (raw != null && !raw.isEmpty()) {
                        boxes = new JsonArray();
                        for (JsonElement element : raw) {
                            JsonObject box = element.getAsJsonObject();
                            JsonObject min = box.getAsJsonObject("Min");
                            JsonObject max = box.getAsJsonObject("Max");
                            // Some hitboxes omit a coordinate (Torch_Medium
                            // has no Min.Y, Teleporter no Min.Z): omitted
                            // means 0, not a reason to drop the whole box.
                            JsonArray values = new JsonArray();
                            values.add(coord(min, "X"));
                            values.add(coord(min, "Y"));
                            values.add(coord(min, "Z"));
                            values.add(coord(max, "X"));
                            values.add(coord(max, "Y"));
                            values.add(coord(max, "Z"));
                            boxes.add(values);
                        }
                    }
                }
            } catch (IOException | RuntimeException ignored) {
            }
        }
        HITBOX_CACHE.put(hitboxType, boxes);
        return boxes;
    }

    /**
     * The rotation indices a block can actually carry, from its
     * VariantRotation/RandomRotation values. Declaring only these keeps
     * permutation counts low; declaring all 64 brings back "?" blocks.
     * Index = roll * 16 + pitch * 4 + yaw.
     */
    private static java.util.List<Integer> rotationSet(BlockType blockType, JsonObject json) {
        java.util.Set<Integer> rotations = new java.util.TreeSet<>();
        rotations.add(0);
        String variant = enumValue(blockType, "getVariantRotation");
        if ((variant.isEmpty() || variant.equals("none")) && json != null) {
            variant = jsonString(json, "VariantRotation");
        }
        switch (variant) {
            case "nesw", "wall" -> rotations.addAll(java.util.List.of(0, 1, 2, 3));
            case "updown", "updownnesw" -> {
                // Slabs/branches carry pitch 90 too (e.g. index 5 =
                // yaw 90 + pitch 90), not only upright/inverted.
                for (int rotation = 0; rotation < 16; rotation++) {
                    rotations.add(rotation);
                }
            }
            case "pipe", "doublepipe", "doblepipe" -> {
                for (int rotation = 0; rotation < 16; rotation++) {
                    rotations.add(rotation);
                }
            }
            default -> {
            }
        }
        String random = enumValue(blockType, "getRandomRotation");
        if ((random.isEmpty() || random.equals("none")) && json != null) {
            random = jsonString(json, "RandomRotation");
        }
        switch (random) {
            case "yawstep90", "yawstep1xz" -> rotations.addAll(
                    java.util.List.of(0, 1, 2, 3));
            case "yawpitchstep1" -> {
                for (int rotation = 0; rotation < 16; rotation++) {
                    rotations.add(rotation);
                }
            }
            case "yawpitchrollstep1" -> {
                for (int rotation = 0; rotation < 64; rotation++) {
                    rotations.add(rotation);
                }
            }
            default -> {
            }
        }
        return java.util.List.copyOf(rotations);
    }

    private static JsonArray rotatedHitbox(JsonArray hitbox, int rotation) {
        if (hitbox == null) {
            return null;
        }
        int yaw = rotation & 3;
        int pitch = (rotation >> 2) & 3;
        int roll = (rotation >> 4) & 3;
        JsonArray rotated = new JsonArray();
        for (JsonElement element : hitbox) {
            JsonArray values = element.getAsJsonArray();
            double[] min = {values.get(0).getAsDouble(), values.get(1).getAsDouble(),
                    values.get(2).getAsDouble()};
            double[] max = {values.get(3).getAsDouble(), values.get(4).getAsDouble(),
                    values.get(5).getAsDouble()};
            double[][] corners = new double[8][];
            int index = 0;
            for (double x : new double[]{min[0], max[0]}) {
                for (double y : new double[]{min[1], max[1]}) {
                    for (double z : new double[]{min[2], max[2]}) {
                        double[] point = {x - 0.5, y - 0.5, z - 0.5};
                        for (int i = 0; i < pitch; i++) {
                            point = new double[]{point[0], -point[2], point[1]};
                        }
                        for (int i = 0; i < yaw; i++) {
                            point = new double[]{-point[2], point[1], point[0]};
                        }
                        for (int i = 0; i < roll; i++) {
                            point = new double[]{-point[1], point[0], point[2]};
                        }
                        corners[index++] = point;
                    }
                }
            }
            JsonArray box = new JsonArray();
            for (int axis = 0; axis < 3; axis++) {
                double low = Double.MAX_VALUE;
                for (double[] corner : corners) {
                    low = Math.min(low, corner[axis]);
                }
                box.add(low + 0.5);
            }
            for (int axis = 0; axis < 3; axis++) {
                double high = -Double.MAX_VALUE;
                for (double[] corner : corners) {
                    high = Math.max(high, corner[axis]);
                }
                box.add(high + 0.5);
            }
            rotated.add(box);
        }
        return rotated;
    }

    private static String jsonString(JsonObject json, String field) {
        JsonElement element = json == null ? null : json.get(field);
        return element != null && element.isJsonPrimitive()
                && element.getAsJsonPrimitive().isString()
                ? element.getAsString().toLowerCase(Locale.ROOT).replace("_", "")
                : "";
    }

    private static boolean jsonRotatable(JsonObject json) {
        if (json == null) {
            return false;
        }
        String variant = jsonString(json, "VariantRotation");
        String random = jsonString(json, "RandomRotation");
        String flip = jsonString(json, "FlipType");
        return (!variant.isEmpty() && !variant.equals("none"))
                || (!random.isEmpty() && !random.equals("none"))
                || (!flip.isEmpty() && !flip.equals("symmetric"));
    }

    /**
     * Extracted Hytale assets live in modDirectory/server (see
     * ItemsTranslator), while resourcePackDirectory is
     * modDirectory/resource_packs/Hytale Items. Resolving "server" from
     * the resource_packs folder pointed at a directory that does not
     * exist, so item JSONs and hitbox files were silently never found.
     */
    private static Path serverAssetsDirectory(Path resourcePackDirectory) {
        Path resourcePacks = resourcePackDirectory.getParent();
        if (resourcePacks == null) {
            return null;
        }
        Path modDirectory = resourcePacks.getParent();
        Path inMod = modDirectory == null ? null : modDirectory.resolve("server");
        if (inMod != null && Files.isDirectory(inMod)) {
            return inMod;
        }
        Path inPacks = resourcePacks.resolve("server");
        return Files.isDirectory(inPacks) ? inPacks : inMod;
    }

    private static Map<String, JsonObject> loadItemJsons(Path resourcePackDirectory) {
        Map<String, JsonObject> items = new HashMap<>();
        Path serverAssets = serverAssetsDirectory(resourcePackDirectory);
        if (serverAssets == null) {
            return items;
        }
        Path itemsDirectory = serverAssets.resolve(Path.of("Server", "Item", "Items"));
        if (!Files.isDirectory(itemsDirectory)) {
            return items;
        }
        try (Stream<Path> files = Files.walk(itemsDirectory)) {
            for (Path file : files.filter(Files::isRegularFile)
                    .filter(f -> f.getFileName().toString().endsWith(".json")).toList()) {
                try {
                    String name = file.getFileName().toString();
                    items.putIfAbsent(name.substring(0, name.length() - 5), readJsonObject(file));
                } catch (IOException | RuntimeException ignored) {
                }
            }
        } catch (IOException ignored) {
        }
        return items;
    }

    private static JsonObject resolvedBlockTypeJson(
            String blockId, Map<String, JsonObject> itemsById) {
        if (blockId == null) {
            return null;
        }
        String baseId = blockId.contains("_State_Definitions_")
                ? blockId.substring(0, blockId.indexOf("_State_Definitions_"))
                : blockId;
        JsonObject item = resolveParentJson(baseId, itemsById, new java.util.TreeSet<>());
        if (item == null || !item.has("BlockType")
                || !item.get("BlockType").isJsonObject()) {
            return null;
        }
        JsonObject blockType = item.getAsJsonObject("BlockType").deepCopy();
        if (blockId.contains("_State_Definitions_")) {
            String state = blockId.substring(
                    blockId.indexOf("_State_Definitions_") + "_State_Definitions_".length());
            JsonObject definitions = blockType.has("State")
                    && blockType.getAsJsonObject("State").has("Definitions")
                    ? blockType.getAsJsonObject("State").getAsJsonObject("Definitions")
                    : null;
            if (definitions != null) {
                for (Map.Entry<String, JsonElement> entry : definitions.entrySet()) {
                    if (entry.getKey().equalsIgnoreCase(state)
                            && entry.getValue().isJsonObject()) {
                        for (Map.Entry<String, JsonElement> field
                                : entry.getValue().getAsJsonObject().entrySet()) {
                            blockType.add(field.getKey(), field.getValue().deepCopy());
                        }
                    }
                }
            }
        }
        return blockType;
    }

    private static JsonObject resolveParentJson(
            String itemId, Map<String, JsonObject> itemsById, java.util.Set<String> seen) {
        JsonObject item = itemsById.get(itemId);
        if (item == null || !seen.add(itemId)) {
            return item;
        }
        JsonElement parentElement = item.get("Parent");
        if (parentElement == null || !parentElement.isJsonPrimitive()
                || !parentElement.getAsJsonPrimitive().isString()) {
            return item;
        }
        JsonObject parent = resolveParentJson(
                parentElement.getAsString(), itemsById, seen);
        if (parent == null) {
            return item;
        }
        JsonObject merged = parent.deepCopy();
        for (Map.Entry<String, JsonElement> entry : item.entrySet()) {
            if (entry.getKey().equals("BlockType") && entry.getValue().isJsonObject()
                    && merged.has("BlockType") && merged.get("BlockType").isJsonObject()) {
                JsonObject blockType = merged.getAsJsonObject("BlockType");
                for (Map.Entry<String, JsonElement> field
                        : entry.getValue().getAsJsonObject().entrySet()) {
                    blockType.add(field.getKey(), field.getValue().deepCopy());
                }
            } else if (!entry.getKey().equals("Parent")) {
                merged.add(entry.getKey(), entry.getValue().deepCopy());
            }
        }
        return merged;
    }

    private static String enumValue(BlockType blockType, String method) {
        try {
            Object value = blockType.getClass().getMethod(method).invoke(blockType);
            return value == null ? "" : String.valueOf(value)
                    .toLowerCase(java.util.Locale.ROOT).replace("_", "");
        } catch (ReflectiveOperationException e) {
            return "";
        }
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
