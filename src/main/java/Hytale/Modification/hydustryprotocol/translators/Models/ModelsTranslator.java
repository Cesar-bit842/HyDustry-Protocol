package Hytale.Modification.hydustryprotocol.translators.Models;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.hypixel.hytale.logger.HytaleLogger;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

public final class ModelsTranslator {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final double BEDROCK_UNITS_PER_HYTALE_UNIT = 0.5;
    private static final String[] HYTALE_FACES = {"right", "left", "top", "bottom", "front", "back"};

    private ModelsTranslator() {
    }

    public static TranslationResult translate(
            Path serverAssets,
            Path packDirectory,
            HytaleLogger logger
    ) throws IOException {
        Path itemsDirectory = serverAssets.resolve(Path.of("Server", "Item", "Items")).toAbsolutePath().normalize();
        Path commonDirectory = serverAssets.resolve("Common").toAbsolutePath().normalize();
        if (!Files.isDirectory(itemsDirectory) || !Files.isDirectory(commonDirectory)) {
            throw new IOException("Assets.zip is missing Server/Item/Items or Common");
        }

        Map<String, ModelRequest> requests = collectModelRequests(itemsDirectory);
        Path blockModelsDirectory = packDirectory.resolve(Path.of("models", "blocks"));
        Files.createDirectories(blockModelsDirectory);
        copyCubeGeometry(blockModelsDirectory);

        JsonArray indexEntries = new JsonArray();
        Set<String> usedIdentifiers = new TreeSet<>();
        int geometryCount = 0;
        int shapeCount = 0;
        int missingModels = 0;
        int fallbackTextureSizes = 0;
        int oversizedModels = 0;

        for (ModelRequest request : requests.values()) {
            Path modelFile = resolveBlockModel(commonDirectory, request.modelPath());
            if (modelFile == null) {
                missingModels++;
                continue;
            }

            JsonObject model;
            try (var reader = Files.newBufferedReader(modelFile)) {
                JsonElement parsed = JsonParser.parseReader(reader);
                if (!parsed.isJsonObject()) {
                    throw new IOException("Block model root must be an object: " + modelFile);
                }
                model = parsed.getAsJsonObject();
            } catch (RuntimeException e) {
                throw new IOException("Could not parse Hytale block model " + modelFile, e);
            }

            JsonElement nodesElement = model.get("nodes");
            if (nodesElement == null || !nodesElement.isJsonArray()) {
                throw new IOException("Hytale block model has no nodes array: " + modelFile);
            }

            TextureDimensions textureDimensions = findTextureDimensions(commonDirectory, request.texturePaths());
            if (textureDimensions == null) {
                textureDimensions = new TextureDimensions(128, 128);
                fallbackTextureSizes++;
            }

            String geometryIdentifier = uniqueIdentifier(request.key(), request.modelPath(), request.scale(),
                    usedIdentifiers);
            GeometryBuilder builder = new GeometryBuilder(request.scale());
            JsonArray nodes = nodesElement.getAsJsonArray();
            for (int i = 0; i < nodes.size(); i++) {
                JsonElement node = nodes.get(i);
                if (node.isJsonObject()) {
                    walkNode(node.getAsJsonObject(), new Vec3(0, 0, 0), Quaternion.IDENTITY,
                            "root_" + (i + 1), builder);
                }
            }
            if (builder.bones.isEmpty()) {
                logger.atWarning().log("Hytale model contains no visible box or quad shapes: " + request.modelPath());
                continue;
            }

            if (builder.bounds.width() > 30 || builder.bounds.height() > 30 || builder.bounds.depth() > 30) {
                oversizedModels++;
            }
            writeGeometry(blockModelsDirectory, geometryIdentifier, builder, textureDimensions,
                    request.rotatable);
            indexEntries.add(indexEntry(request, geometryIdentifier, textureDimensions));
            geometryCount++;
            shapeCount += builder.shapeCount;
        }

        writeModelIndex(packDirectory.resolve("hydustry_model_map.dat"), indexEntries);
        if (missingModels > 0) {
            logger.atWarning().log("Skipped " + missingModels
                    + " Hytale block model reference(s) that were missing or outside Common/Blocks");
        }
        if (fallbackTextureSizes > 0) {
            logger.atWarning().log("Used 128x128 fallback texture dimensions for "
                    + fallbackTextureSizes + " model(s) without a readable CustomModelTexture");
        }
        if (oversizedModels > 0) {
            logger.atWarning().log(oversizedModels
                    + " generated model(s) exceed Bedrock's usual custom-block geometry size limit");
        }
        logger.atInfo().log("Translated " + geometryCount + " Hytale block model(s) into "
                + shapeCount + " Bedrock geometry bone(s)");
        return new TranslationResult(geometryCount, shapeCount, missingModels, fallbackTextureSizes, oversizedModels);
    }

    /**
     * A block is rotatable when RandomRotation, VariantRotation or FlipType
     * is non-default (FlipType defaults to Symmetric, the others to None).
     * RotationYawPlacementOffset does not count.
     */
    private static boolean isRotatable(JsonObject blockType) {
        return nonDefault(blockType, "RandomRotation", "None")
                || nonDefault(blockType, "VariantRotation", "None")
                || nonDefault(blockType, "FlipType", "Symmetric");
    }

    private static java.util.Set<Integer> rotationVariants(
            JsonObject blockType) {
        // Pre-rotated geometries only for rotations this block type can
        // carry. Index = roll * 16 + pitch * 4 + yaw.
        java.util.Set<Integer> variants = new java.util.TreeSet<>();
        String variant = stringValue(blockType, "VariantRotation");
        switch (variant) {
            case "nesw", "wall" -> variants.addAll(java.util.List.of(1, 2, 3));
            case "updown", "updownnesw" -> {
                for (int rotation = 1; rotation < 16; rotation++) {
                    variants.add(rotation);
                }
            }
            case "pipe", "doublepipe", "doblepipe" -> {
                // Slabs/logs/branches: yaw+pitch covers bottom/top and
                // every vertical facing; Pipe alone is not only the
                // three tube axes once slabs use it.
                for (int rotation = 1; rotation < 16; rotation++) {
                    variants.add(rotation);
                }
            }
            default -> {
            }
        }
        String random = stringValue(blockType, "RandomRotation");
        switch (random) {
            case "yawstep90", "yawstep1xz" -> variants.addAll(java.util.List.of(1, 2, 3));
            case "yawpitchstep1" -> {
                for (int rotation = 1; rotation < 16; rotation++) {
                    variants.add(rotation);
                }
            }
            case "yawpitchrollstep1" -> {
                for (int rotation = 1; rotation < 64; rotation++) {
                    variants.add(rotation);
                }
            }
            default -> {
            }
        }
        return variants;
    }

    static double[] preRotationEulerDegrees(int rotation) {
        int yaw = rotation & 3;
        int pitch = (rotation >> 2) & 3;
        int roll = (rotation >> 4) & 3;
        return new double[]{-pitch * 90.0, -yaw * 90.0, roll * 90.0};
    }

    private static String stringValue(JsonObject object, String field) {
        JsonElement element = object.get(field);
        return element != null && element.isJsonPrimitive()
                && element.getAsJsonPrimitive().isString()
                ? element.getAsString().toLowerCase(java.util.Locale.ROOT).replace("_", "")
                : "";
    }

    private static boolean nonDefault(JsonObject object, String field, String defaultValue) {
        JsonElement element = object.get(field);
        return element != null && element.isJsonPrimitive()
                && element.getAsJsonPrimitive().isString()
                && !element.getAsString().equalsIgnoreCase(defaultValue);
    }

    /**
     * Pre-rotated geometry variants for yaw (indices 1-3) and inverted yaw
     * (indices 8-11, pitch 180 + yaw, e.g. upside-down stairs). Each variant
     * wraps the original bones in a rotated root bone, so no live
     * transformation component is needed on the client.
     */
    private static void writeRotatedGeometries(
            Path outputDirectory,
            String identifier,
            GeometryBuilder builder,
            TextureDimensions dimensions,
            java.util.Set<Integer> rotations
    ) throws IOException {
        for (int rotation : rotations) {
            JsonArray bones = JsonParser.parseString(GSON.toJson(builder.bones)).getAsJsonArray();
            for (JsonElement boneElement : bones) {
                boneElement.getAsJsonObject().addProperty("parent", "hydustry_rotation_root");
            }
            JsonObject rootBone = new JsonObject();
            rootBone.addProperty("name", "hydustry_rotation_root");
            // Rotate around the block centre: pivoting at the base
            // sends pitch/roll variants outside the block volume and
            // the client discards the geometry (invalid voxel shape
            // handle, culling defaults to minecraft:empty).
            rootBone.add("pivot", vectorArray(0, 8, 0));
            double[] rotationDegrees = preRotationEulerDegrees(rotation);
            rootBone.add("rotation",
                    vectorArray(rotationDegrees[0], rotationDegrees[1], rotationDegrees[2]));
            JsonArray allBones = new JsonArray();
            allBones.add(rootBone);
            allBones.addAll(bones);

            JsonObject description = new JsonObject();
            description.addProperty("identifier", identifier + "_r" + rotation);
            description.addProperty("texture_width", dimensions.width());
            description.addProperty("texture_height", dimensions.height());
            description.addProperty("visible_bounds_width", 2);
            description.addProperty("visible_bounds_height", 2);
            description.add("visible_bounds_offset", vectorArray(0, 0.5, 0));
            JsonObject geometry = new JsonObject();
            geometry.add("description", description);
            geometry.add("bones", allBones);
            JsonArray geometries = new JsonArray();
            geometries.add(geometry);
            JsonObject root = new JsonObject();
            root.addProperty("format_version", "1.21.0");
            root.add("minecraft:geometry", geometries);
            Path output = outputDirectory.resolve(
                    identifier.substring("geometry.".length()) + "_r" + rotation + ".geo.json");
            Files.writeString(output, GSON.toJson(root));
        }
    }

    private static void copyCubeGeometry(Path blockModelsDirectory) throws IOException {
        try (InputStream input = ModelsTranslator.class.getResourceAsStream("/bedrock/Cube.geo.json")) {
            if (input == null) {
                throw new IOException("Bundled Bedrock cube geometry is missing");
            }
            Files.copy(input, blockModelsDirectory.resolve("Cube.geo.json"), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static Map<String, ModelRequest> collectModelRequests(Path itemsDirectory) throws IOException {
        Map<String, ModelRequest> requests = new TreeMap<>();
        Map<String, JsonObject> itemsById = new TreeMap<>();
        // "Parent" values are bare item ids (e.g. Wood_Oak_Branch_Long),
        // while itemsById keys are lowercased relative paths, so parent
        // lookups against itemsById never matched. Index by file name too.
        Map<String, JsonObject> itemsByBareId = new TreeMap<>();
        try (Stream<Path> files = Files.walk(itemsDirectory)) {
            for (Path jsonFile : files.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".json"))
                    .sorted()
                    .toList()) {
                JsonObject item;
                try (var reader = Files.newBufferedReader(jsonFile)) {
                    JsonElement parsed = JsonParser.parseReader(reader);
                    if (!parsed.isJsonObject()) {
                        throw new IOException("Item JSON must contain an object: " + jsonFile);
                    }
                    item = parsed.getAsJsonObject();
                } catch (RuntimeException e) {
                    throw new IOException("Could not parse item JSON " + jsonFile, e);
                }

                String itemId = assetIdentifier(itemsDirectory.relativize(jsonFile));
                itemsById.put(itemId, item);
                String fileName = jsonFile.getFileName().toString();
                itemsByBareId.putIfAbsent(
                        fileName.substring(0, fileName.length() - ".json".length()), item);
            }
        }
        for (Map.Entry<String, JsonObject> entry : itemsById.entrySet()) {
            JsonObject item = resolveParent(entry.getValue(), itemsByBareId, new TreeSet<>());
            JsonElement blockType = item.get("BlockType");
            if (blockType == null || !blockType.isJsonObject()) {
                continue;
            }
            Set<String> texturePaths = new TreeSet<>();
            collectPngPaths(blockType, texturePaths);
            collectModels(blockType, 1.0, entry.getKey(), texturePaths, requests,
                    rotationVariants(blockType.getAsJsonObject()));
        }
        return requests;
    }


    /**
     * Items can inherit from a Parent item (e.g. Wood_Birch_Branch_Long
     * extends Wood_Oak_Branch_Long and only overrides texture/color).
     * Merge the parent chain under the child; child fields win, and
     * BlockType is merged field by field.
     */
    private static JsonObject resolveParent(
            JsonObject item,
            Map<String, JsonObject> itemsById,
            Set<String> seen
    ) {
        JsonElement parentElement = item.get("Parent");
        if (parentElement == null || !parentElement.isJsonPrimitive()
                || !parentElement.getAsJsonPrimitive().isString()) {
            return item;
        }
        String parentId = parentElement.getAsString();
        if (!seen.add(parentId)) {
            return item;
        }
        JsonObject parent = itemsById.get(parentId);
        if (parent == null) {
            return item;
        }
        JsonObject merged = resolveParent(parent, itemsById, seen).deepCopy();
        for (Map.Entry<String, JsonElement> entry : item.entrySet()) {
            if (entry.getKey().equals("BlockType")
                    && entry.getValue().isJsonObject()
                    && merged.has("BlockType")
                    && merged.get("BlockType").isJsonObject()) {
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

    private static void collectModels(
            JsonElement element,
            double inheritedScale,
            String itemId,
            Set<String> texturePaths,
            Map<String, ModelRequest> requests,
            java.util.Set<Integer> rotatable
    ) throws IOException {
        if (element.isJsonArray()) {
            for (JsonElement child : element.getAsJsonArray()) {
                collectModels(child, inheritedScale, itemId, texturePaths, requests, rotatable);
            }
            return;
        }
        if (!element.isJsonObject()) {
            return;
        }
        JsonObject object = element.getAsJsonObject();
        // State definitions (e.g. fence/wall/roof corner and T states) can
        // carry their own RandomRotation/VariantRotation/FlipType. Hytale
        // exposes those states as separate BlockTypes named
        // <Block>_State_Definitions_<State>, so their models need the
        // pre-rotated geometries too, not only the top-level BlockType's.
        java.util.Set<Integer> effectiveRotatable = new java.util.TreeSet<>(rotatable);
        effectiveRotatable.addAll(rotationVariants(object));
        double scale = number(object, "CustomModelScale", inheritedScale);
        if (!Double.isFinite(scale) || scale <= 0) {
            throw new IOException("Invalid CustomModelScale in item " + itemId + ": " + scale);
        }

        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            if (entry.getKey().equals("CustomModel")) {
                Set<String> modelPaths = new TreeSet<>();
                collectStrings(entry.getValue(), modelPaths);
                for (String modelPath : modelPaths) {
                    if (!modelPath.toLowerCase(Locale.ROOT).endsWith(".blockymodel")) {
                        continue;
                    }
                    String normalizedPath = normalizeModelReference(modelPath);
                    if (normalizedPath == null) {
                        continue;
                    }
                    String key = normalizedPath + "|" + Double.toString(scale);
                    ModelRequest request = requests.computeIfAbsent(key,
                            unused -> new ModelRequest(key, normalizedPath, scale));
                    request.rotatable.addAll(effectiveRotatable);
                    request.itemIds().add(itemId);
                    request.texturePaths().addAll(texturePaths);
                }
            } else if (!entry.getKey().equals("CustomModelScale")) {
                collectModels(entry.getValue(), scale, itemId, texturePaths, requests, effectiveRotatable);
            }
        }
    }

    private static String normalizeModelReference(String rawReference) {
        String reference = rawReference.replace('\\', '/');
        if (reference.startsWith("Common/")) {
            reference = reference.substring("Common/".length());
        }
        try {
            Path relative = Path.of(reference);
            if (relative.isAbsolute() || relative.startsWith("..") || !reference.startsWith("Blocks/")) {
                return null;
            }
            return relative.normalize().toString().replace('\\', '/');
        } catch (InvalidPathException e) {
            return null;
        }
    }

    private static Path resolveBlockModel(Path commonDirectory, String modelPath) {
        try {
            Path relative = Path.of(modelPath);
            Path normalizedCommon = commonDirectory.toAbsolutePath().normalize();
            Path source = normalizedCommon.resolve(relative).normalize();
            if (!source.startsWith(normalizedCommon.resolve("Blocks").normalize())
                    || !Files.isRegularFile(source)) {
                return null;
            }
            return source;
        } catch (InvalidPathException e) {
            return null;
        }
    }

    private static TextureDimensions findTextureDimensions(Path commonDirectory, Set<String> texturePaths)
            throws IOException {
        for (String reference : texturePaths) {
            String normalizedReference = reference.replace('\\', '/');
            if (normalizedReference.startsWith("Common/")) {
                normalizedReference = normalizedReference.substring("Common/".length());
            }
            try {
                Path relative = Path.of(normalizedReference);
                if (relative.isAbsolute() || relative.startsWith("..")) {
                    continue;
                }
                Path source = commonDirectory.resolve(relative).normalize();
                if (!source.startsWith(commonDirectory) || !Files.isRegularFile(source)) {
                    continue;
                }
                BufferedImage image = ImageIO.read(source.toFile());
                if (image != null) {
                    return new TextureDimensions(image.getWidth(), image.getHeight());
                }
            } catch (InvalidPathException ignored) {
                // Invalid optional texture references are handled by the texture translator.
            }
        }
        return null;
    }

    private static void collectPngPaths(JsonElement element, Set<String> paths) {
        if (element.isJsonObject()) {
            for (JsonElement child : element.getAsJsonObject().asMap().values()) {
                collectPngPaths(child, paths);
            }
        } else if (element.isJsonArray()) {
            for (JsonElement child : element.getAsJsonArray()) {
                collectPngPaths(child, paths);
            }
        } else if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
            String value = element.getAsString();
            if (value.toLowerCase(Locale.ROOT).endsWith(".png")) {
                paths.add(value);
            }
        }
    }

    private static void collectStrings(JsonElement element, Set<String> values) {
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
            values.add(element.getAsString());
        } else if (element.isJsonArray()) {
            for (JsonElement child : element.getAsJsonArray()) {
                collectStrings(child, values);
            }
        } else if (element.isJsonObject()) {
            for (JsonElement child : element.getAsJsonObject().asMap().values()) {
                collectStrings(child, values);
            }
        }
    }

    private static void walkNode(
            JsonObject node,
            Vec3 parentPosition,
            Quaternion parentOrientation,
            String nodePath,
            GeometryBuilder builder
    ) {
        JsonObject shape = object(node, "shape");
        if (shape != null && !bool(shape, "visible", true)) {
            return;
        }

        Vec3 localPosition = vector(object(node, "position"), new Vec3(0, 0, 0));
        Quaternion localOrientation = quaternion(object(node, "orientation"));
        Quaternion worldOrientation = parentOrientation.multiply(localOrientation);
        Vec3 offset = shape == null ? new Vec3(0, 0, 0)
                : vector(object(shape, "offset"), new Vec3(0, 0, 0));
        Vec3 local = localPosition.add(localOrientation.rotate(offset));
        Vec3 worldPosition = parentPosition.add(parentOrientation.rotate(local));
        Vec3 shapeCenter = worldPosition;

        if (shape != null) {
            String type = string(shape, "type", "none").toLowerCase(Locale.ROOT);
            if (type.equals("box") || type.equals("quad")) {
                addShape(shape, type.equals("quad"), shapeCenter, worldOrientation, nodePath, builder);
            }
        }

        JsonElement children = node.get("children");
        if (children != null && children.isJsonArray()) {
            JsonArray array = children.getAsJsonArray();
            for (int i = 0; i < array.size(); i++) {
                JsonElement child = array.get(i);
                if (child.isJsonObject()) {
                    String childName = string(child.getAsJsonObject(), "name", "node");
                    walkNode(child.getAsJsonObject(), worldPosition, worldOrientation,
                            nodePath + "_" + safeName(childName) + "_" + (i + 1), builder);
                }
            }
        }
    }

    private static void addShape(
            JsonObject shape,
            boolean quad,
            Vec3 center,
            Quaternion orientation,
            String nodePath,
            GeometryBuilder builder
    ) {
        JsonObject settings = object(shape, "settings");
        Vec3 size = vector(settings == null ? null : object(settings, "size"), new Vec3(0, 0, 0));
        Vec3 stretch = vector(object(shape, "stretch"), new Vec3(1, 1, 1));
        int quadAxis = -1;
        int quadSign = 1;
        if (quad) {
            String normal = string(settings, "normal", "+Z");
            if (normal.length() != 2 || "+-".indexOf(normal.charAt(0)) < 0
                    || "XYZ".indexOf(Character.toUpperCase(normal.charAt(1))) < 0) {
                normal = "+Z";
            }
            quadSign = normal.charAt(0) == '-' ? -1 : 1;
            switch (Character.toUpperCase(normal.charAt(1))) {
                case 'X' -> {
                    quadAxis = 0;
                    size = new Vec3(0, size.y(), size.x());
                }
                case 'Y' -> {
                    quadAxis = 1;
                    size = new Vec3(size.x(), 0, size.y());
                }
                default -> {
                    quadAxis = 2;
                    size = new Vec3(size.x(), size.y(), 0);
                }
            }
        }

        Vec3 scaledSize = new Vec3(
                size.x() * stretch.x() * builder.modelScale,
                size.y() * stretch.y() * builder.modelScale,
                size.z() * stretch.z() * builder.modelScale
        );
        Vec3 extents = new Vec3(
                Math.abs(scaledSize.x()) * BEDROCK_UNITS_PER_HYTALE_UNIT,
                Math.abs(scaledSize.y()) * BEDROCK_UNITS_PER_HYTALE_UNIT,
                Math.abs(scaledSize.z()) * BEDROCK_UNITS_PER_HYTALE_UNIT
        );
        if (quad && (axis(extents, (quadAxis + 1) % 3) == 0 || axis(extents, (quadAxis + 2) % 3) == 0)) {
            return;
        }
        if (!quad && (extents.x() == 0 || extents.y() == 0 || extents.z() == 0)) {
            return;
        }

        double coordinateScale = builder.modelScale * BEDROCK_UNITS_PER_HYTALE_UNIT;
        Vec3 bedrockCenter = new Vec3(
                -center.x() * coordinateScale,
                center.y() * coordinateScale,
                center.z() * coordinateScale
        );
        Vec3 cubeOrigin = bedrockCenter.subtract(extents.multiply(0.5));
        JsonObject cube = new JsonObject();
        cube.add("origin", vectorArray(cubeOrigin));
        cube.add("size", vectorArray(extents));

        JsonObject uv = new JsonObject();
        if (quad) {
            int widthAxis = quadWidthAxis(quadAxis);
            int heightAxis = quadHeightAxis(quadAxis);
            int normalSign = axis(stretch, quadAxis) < 0 ? -1 : 1;
            String face = quadFace(quadAxis, quadSign * normalSign);
            JsonObject faceLayout = object(object(shape, "textureLayout"), "front");
            addFaceUv(uv, face, faceLayout, size,
                    axis(stretch, widthAxis) < 0, axis(stretch, heightAxis) < 0);
            if (bool(shape, "doubleSided", false)) {
                addFaceUv(uv, oppositeFace(face), faceLayout, size,
                        axis(stretch, widthAxis) < 0, axis(stretch, heightAxis) < 0);
            }
        } else {
            JsonObject textureLayout = object(shape, "textureLayout");
            for (String hytaleFace : HYTALE_FACES) {
                int normalAxis = faceNormalAxis(hytaleFace);
                int widthAxis = faceWidthAxis(hytaleFace);
                int heightAxis = faceHeightAxis(hytaleFace);
                String sourceFace = axis(stretch, normalAxis) < 0
                        ? oppositeHytaleFace(hytaleFace) : hytaleFace;
                JsonObject faceLayout = object(textureLayout, sourceFace);
                if (faceLayout != null) {
                    addFaceUv(uv, bedrockFace(hytaleFace), faceLayout, size,
                            axis(stretch, widthAxis) < 0, axis(stretch, heightAxis) < 0);
                }
            }
        }
        cube.add("uv", uv);

        JsonArray cubes = new JsonArray();
        cubes.add(cube);
        JsonObject bone = new JsonObject();
        bone.addProperty("name", safeName(nodePath) + "_" + (builder.shapeCount + 1));
        bone.add("pivot", vectorArray(bedrockCenter));
        bone.add("rotation", vectorArray(orientation.toBedrockEulerDegrees()));
        bone.add("cubes", cubes);
        builder.bones.add(bone);
        builder.shapeCount++;
        builder.bounds.includeHytale(center, scaledSize, orientation, coordinateScale);
    }

    private static void addFaceUv(
            JsonObject uvObject,
            String faceName,
            JsonObject face,
            Vec3 size,
            boolean flipU,
            boolean flipV
    ) {
        if (face == null) {
            return;
        }
        int widthAxis;
        int heightAxis;
        switch (faceName) {
            case "east", "west" -> {
                widthAxis = 2;
                heightAxis = 1;
            }
            case "up", "down" -> {
                widthAxis = 0;
                heightAxis = 2;
            }
            default -> {
                widthAxis = 0;
                heightAxis = 1;
            }
        }

        double width = Math.abs(axis(size, widthAxis));
        double height = Math.abs(axis(size, heightAxis));
        JsonObject mirror = object(face, "mirror");
        double mirrorX = bool(mirror, "x", false) ^ flipU ? -1 : 1;
        double mirrorY = bool(mirror, "y", false) ^ flipV ? -1 : 1;
        int angle = (int) Math.round(number(face, "angle", 0));
        angle = ((angle % 360) + 360) % 360;
        if (angle % 90 != 0) {
            angle = 0;
        }

        JsonObject offset = object(face, "offset");
        double offsetX = number(offset, "x", 0);
        double offsetY = number(offset, "y", 0);
        double uvX1;
        double uvY1;
        double uvX2;
        double uvY2;
        switch (angle) {
            case 90 -> {
                double previousWidth = width;
                width = height;
                height = previousWidth;
                double previousMirror = mirrorX;
                mirrorX = mirrorY;
                mirrorY = previousMirror;
                mirrorX *= -1;
                uvX1 = offsetX;
                uvY1 = offsetY + height * mirrorY;
                uvX2 = offsetX + width * mirrorX;
                uvY2 = offsetY;
            }
            case 270 -> {
                double previousWidth = width;
                width = height;
                height = previousWidth;
                double previousMirror = mirrorX;
                mirrorX = mirrorY;
                mirrorY = previousMirror;
                mirrorY *= -1;
                uvX1 = offsetX + width * mirrorX;
                uvY1 = offsetY;
                uvX2 = offsetX;
                uvY2 = offsetY + height * mirrorY;
            }
            case 180 -> {
                mirrorX *= -1;
                mirrorY *= -1;
                uvX1 = offsetX + width * mirrorX;
                uvY1 = offsetY + height * mirrorY;
                uvX2 = offsetX;
                uvY2 = offsetY;
            }
            default -> {
                uvX1 = offsetX;
                uvY1 = offsetY;
                uvX2 = offsetX + width * mirrorX;
                uvY2 = offsetY + height * mirrorY;
            }
        }

        double uvWidth = uvX2 - uvX1;
        double uvHeight = uvY2 - uvY1;
        double u = uvX1;
        double v = uvY1;
        if (faceName.equals("up") || faceName.equals("down")) {
            u += uvWidth;
            v += uvHeight;
            uvWidth *= -1;
            uvHeight *= -1;
        }

        JsonObject faceUv = new JsonObject();
        faceUv.add("uv", vectorArray(u, v));
        faceUv.add("uv_size", vectorArray(uvWidth, uvHeight));
        if (angle != 0) {
            faceUv.addProperty("uv_rotation", angle);
        }
        uvObject.add(faceName, faceUv);
    }

    private static String quadFace(int axis, int sign) {
        return switch (axis) {
            case 0 -> sign > 0 ? "east" : "west";
            case 1 -> sign > 0 ? "up" : "down";
            default -> sign > 0 ? "south" : "north";
        };
    }

    private static int faceNormalAxis(String face) {
        return switch (face) {
            case "right", "left" -> 0;
            case "top", "bottom" -> 1;
            default -> 2;
        };
    }

    private static int faceWidthAxis(String face) {
        return switch (face) {
            case "right", "left" -> 2;
            default -> 0;
        };
    }

    private static int faceHeightAxis(String face) {
        return switch (face) {
            case "top", "bottom" -> 2;
            default -> 1;
        };
    }

    private static int quadWidthAxis(int normalAxis) {
        return normalAxis == 0 ? 2 : 0;
    }

    private static int quadHeightAxis(int normalAxis) {
        return normalAxis == 0 ? 1 : normalAxis == 1 ? 2 : 1;
    }

    private static String oppositeHytaleFace(String face) {
        return switch (face) {
            case "right" -> "left";
            case "left" -> "right";
            case "top" -> "bottom";
            case "bottom" -> "top";
            case "front" -> "back";
            default -> "front";
        };
    }

    private static String oppositeFace(String face) {
        return switch (face) {
            case "east" -> "west";
            case "west" -> "east";
            case "up" -> "down";
            case "down" -> "up";
            case "north" -> "south";
            default -> "north";
        };
    }

    private static String bedrockFace(String hytaleFace) {
        return switch (hytaleFace) {
            case "right" -> "east";
            case "left" -> "west";
            case "top" -> "up";
            case "bottom" -> "down";
            case "front" -> "south";
            default -> "north";
        };
    }

    private static void writeGeometry(
            Path outputDirectory,
            String identifier,
            GeometryBuilder builder,
            TextureDimensions dimensions,
            java.util.Set<Integer> rotations
    ) throws IOException {
        JsonObject description = new JsonObject();
        description.addProperty("identifier", identifier);
        description.addProperty("texture_width", dimensions.width());
        description.addProperty("texture_height", dimensions.height());
        description.addProperty("visible_bounds_width",
                Math.max(1, round(Math.max(builder.bounds.width(), builder.bounds.depth()) / 16.0 + 0.5)));
        description.addProperty("visible_bounds_height", Math.max(1, round(builder.bounds.height() / 16.0 + 0.5)));
        description.add("visible_bounds_offset", vectorArray(
                round(builder.bounds.centerX() / 16.0),
                round(builder.bounds.centerY() / 16.0),
                round(builder.bounds.centerZ() / 16.0)
        ));

        JsonObject geometry = new JsonObject();
        geometry.add("description", description);
        if (rotations == null || rotations.isEmpty()) {
            geometry.add("bones", builder.bones);
        } else {
            // One geometry file per rotation, selected by permutation
            // in BedrockBlockRegistry. bone_visibility could not hide
            // child-bone cubes, so each file carries only its variant.
            java.util.Set<Integer> allRotations = new java.util.TreeSet<>(rotations);
            allRotations.add(0);
            for (int rotation : allRotations) {
                JsonArray allBones = new JsonArray();
                JsonObject rootBone = new JsonObject();
                rootBone.addProperty("name", "subshape_rot_" + rotation);
                rootBone.add("pivot", vectorArray(0, 8, 0));
                double[] rotationDegrees = preRotationEulerDegrees(rotation);
                rootBone.add("rotation",
                        vectorArray(rotationDegrees[0], rotationDegrees[1], rotationDegrees[2]));
                allBones.add(rootBone);
                JsonArray bones = JsonParser.parseString(GSON.toJson(builder.bones)).getAsJsonArray();
                for (JsonElement boneElement : bones) {
                    JsonObject bone = boneElement.getAsJsonObject();
                    String name = bone.has("name") ? bone.get("name").getAsString() : "bone";
                    bone.addProperty("name", name + "_rot_" + rotation);
                    bone.addProperty("parent", "subshape_rot_" + rotation);
                    allBones.add(bone);
                }
                if (rotation == 0) {
                    geometry.add("bones", allBones);
                } else {
                    JsonObject variantDescription = JsonParser
                            .parseString(GSON.toJson(description)).getAsJsonObject();
                    variantDescription.addProperty("identifier", identifier + "_r" + rotation);
                    JsonObject variant = new JsonObject();
                    variant.add("description", variantDescription);
                    variant.add("bones", allBones);
                    JsonArray variantGeometries = new JsonArray();
                    variantGeometries.add(variant);
                    JsonObject variantRoot = new JsonObject();
                    variantRoot.addProperty("format_version", "1.21.0");
                    variantRoot.add("minecraft:geometry", variantGeometries);
                    Path variantOutput = outputDirectory.resolve(
                            identifier.substring("geometry.".length()) + "_r" + rotation + ".geo.json");
                    Files.writeString(variantOutput, GSON.toJson(variantRoot));
                }
            }
        }
        JsonArray geometries = new JsonArray();
        geometries.add(geometry);

        JsonObject root = new JsonObject();
        root.addProperty("format_version", "1.21.0");
        root.add("minecraft:geometry", geometries);
        Path output = outputDirectory.resolve(identifier.substring("geometry.".length()) + ".geo.json");
        Files.writeString(output, GSON.toJson(root));
    }

    private static JsonObject indexEntry(
            ModelRequest request,
            String identifier,
            TextureDimensions dimensions
    ) {
        JsonObject entry = new JsonObject();
        entry.addProperty("source", request.modelPath());
        entry.addProperty("geometry", identifier);
        entry.addProperty("model_scale", request.scale());
        entry.addProperty("texture_width", dimensions.width());
        entry.addProperty("texture_height", dimensions.height());
        JsonArray items = new JsonArray();
        request.itemIds().forEach(items::add);
        entry.add("items", items);
        // BlocksTranslator must only register _rN variants whose geometry
        // was actually generated here; registering a variant without its
        // geometry makes the block solid but invisible on the client.
        JsonArray rotations = new JsonArray();
        request.rotatable.forEach(rotations::add);
        entry.add("rotations", rotations);
        return entry;
    }

    private static void writeModelIndex(Path file, JsonArray entries) throws IOException {
        JsonObject index = new JsonObject();
        index.addProperty("format_version", 1);
        index.add("models", entries);
        Files.writeString(file, GSON.toJson(index));
    }

    private static String uniqueIdentifier(
            String key,
            String modelPath,
            double scale,
            Set<String> usedIdentifiers
    ) {
        String base = "geometry.hydustryprotocol_" + safeName(
                modelPath.replaceFirst("(?i)\\.blockymodel$", "")
        ).toLowerCase(Locale.ROOT);
        if (scale != 1.0) {
            base += "_scale_" + safeName(Double.toString(scale)).toLowerCase(Locale.ROOT);
        }
        String candidate = base;
        if (!usedIdentifiers.add(candidate)) {
            candidate += "_" + Integer.toUnsignedString(key.hashCode(), 16);
            usedIdentifiers.add(candidate);
        }
        return candidate;
    }

    private static JsonObject object(JsonObject object, String key) {
        if (object == null) {
            return null;
        }
        JsonElement value = object.get(key);
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : null;
    }

    private static String string(JsonObject object, String key, String fallback) {
        if (object == null) {
            return fallback;
        }
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString() : fallback;
    }

    private static boolean bool(JsonObject object, String key, boolean fallback) {
        if (object == null) {
            return fallback;
        }
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsBoolean() : fallback;
    }

    private static double number(JsonObject object, String key, double fallback) {
        if (object == null) {
            return fallback;
        }
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()
                ? value.getAsDouble() : fallback;
    }

    private static Vec3 vector(JsonObject object, Vec3 fallback) {
        return object == null ? fallback : new Vec3(
                number(object, "x", fallback.x()),
                number(object, "y", fallback.y()),
                number(object, "z", fallback.z())
        );
    }

    private static Quaternion quaternion(JsonObject object) {
        if (object == null) {
            return Quaternion.IDENTITY;
        }
        return new Quaternion(
                number(object, "x", 0),
                number(object, "y", 0),
                number(object, "z", 0),
                number(object, "w", 1)
        ).normalized();
    }

    private static JsonArray vectorArray(Vec3 vector) {
        return vectorArray(vector.x(), vector.y(), vector.z());
    }

    private static JsonArray vectorArray(double x, double y) {
        JsonArray array = new JsonArray();
        array.add(round(x));
        array.add(round(y));
        return array;
    }

    private static JsonArray vectorArray(double x, double y, double z) {
        JsonArray array = new JsonArray();
        array.add(round(x));
        array.add(round(y));
        array.add(round(z));
        return array;
    }

    private static double axis(Vec3 vector, int axis) {
        return switch (axis) {
            case 0 -> vector.x();
            case 1 -> vector.y();
            default -> vector.z();
        };
    }

    private static double round(double value) {
        return Math.abs(value) < 0.00005 ? 0 : Math.round(value * 10000.0) / 10000.0;
    }

    private static String assetIdentifier(Path relativeJsonPath) {
        String value = relativeJsonPath.toString().replace('\\', '/');
        value = value.substring(0, value.length() - ".json".length());
        return safeName(value).toLowerCase(Locale.ROOT);
    }

    private static String safeName(String value) {
        String safe = value.replace('\\', '_').replace('/', '_').replaceAll("[^A-Za-z0-9_.-]+", "_");
        return safe.isBlank() ? "unnamed" : safe;
    }

    public record TranslationResult(
            int modelCount,
            int shapeCount,
            int missingModels,
            int fallbackTextureSizes,
            int oversizedModels
    ) {
    }

    private record TextureDimensions(int width, int height) {
    }

    private static final class ModelRequest {
        private final String key;
        private final String modelPath;
        private final double scale;
        private final Set<String> itemIds = new TreeSet<>();
        private final Set<String> texturePaths = new TreeSet<>();
        private final java.util.Set<Integer> rotatable = new TreeSet<>();

        private ModelRequest(String key, String modelPath, double scale) {
            this.key = key;
            this.modelPath = modelPath;
            this.scale = scale;
        }

        String key() {
            return key;
        }

        String modelPath() {
            return modelPath;
        }

        double scale() {
            return scale;
        }

        Set<String> itemIds() {
            return itemIds;
        }

        Set<String> texturePaths() {
            return texturePaths;
        }
    }

    private static final class GeometryBuilder {
        private final double modelScale;
        private final JsonArray bones = new JsonArray();
        private final Bounds bounds = new Bounds();
        private int shapeCount;

        private GeometryBuilder(double modelScale) {
            this.modelScale = modelScale;
        }
    }

    private static final class Bounds {
        private double minX = Double.POSITIVE_INFINITY;
        private double minY = Double.POSITIVE_INFINITY;
        private double minZ = Double.POSITIVE_INFINITY;
        private double maxX = Double.NEGATIVE_INFINITY;
        private double maxY = Double.NEGATIVE_INFINITY;
        private double maxZ = Double.NEGATIVE_INFINITY;

        void includeHytale(Vec3 center, Vec3 size, Quaternion orientation, double coordinateScale) {
            for (int corner = 0; corner < 8; corner++) {
                Vec3 localCorner = new Vec3(
                        ((corner & 1) == 0 ? -0.5 : 0.5) * Math.abs(size.x()),
                        ((corner & 2) == 0 ? -0.5 : 0.5) * Math.abs(size.y()),
                        ((corner & 4) == 0 ? -0.5 : 0.5) * Math.abs(size.z())
                );
                Vec3 hytalePoint = center.add(orientation.rotate(localCorner)).multiply(coordinateScale);
                Vec3 point = new Vec3(-hytalePoint.x(), hytalePoint.y(), hytalePoint.z());
                minX = Math.min(minX, point.x());
                minY = Math.min(minY, point.y());
                minZ = Math.min(minZ, point.z());
                maxX = Math.max(maxX, point.x());
                maxY = Math.max(maxY, point.y());
                maxZ = Math.max(maxZ, point.z());
            }
        }

        double width() {
            return maxX - minX;
        }

        double height() {
            return maxY - minY;
        }

        double depth() {
            return maxZ - minZ;
        }

        double centerX() {
            return (minX + maxX) * 0.5;
        }

        double centerY() {
            return (minY + maxY) * 0.5;
        }

        double centerZ() {
            return (minZ + maxZ) * 0.5;
        }
    }

    private record Vec3(double x, double y, double z) {
        Vec3 add(Vec3 other) {
            return new Vec3(x + other.x, y + other.y, z + other.z);
        }

        Vec3 subtract(Vec3 other) {
            return new Vec3(x - other.x, y - other.y, z - other.z);
        }

        Vec3 multiply(double value) {
            return new Vec3(x * value, y * value, z * value);
        }
    }

    private record Quaternion(double x, double y, double z, double w) {
        private static final Quaternion IDENTITY = new Quaternion(0, 0, 0, 1);

        Quaternion normalized() {
            double length = Math.sqrt(x * x + y * y + z * z + w * w);
            return length < 1.0e-12 ? IDENTITY : new Quaternion(x / length, y / length, z / length, w / length);
        }

        Quaternion multiply(Quaternion other) {
            return new Quaternion(
                    w * other.x + x * other.w + y * other.z - z * other.y,
                    w * other.y - x * other.z + y * other.w + z * other.x,
                    w * other.z + x * other.y - y * other.x + z * other.w,
                    w * other.w - x * other.x - y * other.y - z * other.z
            ).normalized();
        }

        Vec3 rotate(Vec3 vector) {
            Vec3 q = new Vec3(x, y, z);
            Vec3 cross = cross(q, vector);
            Vec3 secondCross = cross(q, cross);
            return vector.add(cross.multiply(2 * w)).add(secondCross.multiply(2));
        }

        Vec3 toBedrockEulerDegrees() {
            double m13 = 2 * (x * z + w * y);
            double m23 = 2 * (y * z - w * x);
            double m33 = 1 - 2 * (x * x + y * y);
            double m21 = 2 * (x * y + w * z);
            double m22 = 1 - 2 * (x * x + z * z);
            double m31 = 2 * (x * z - w * y);
            double m11 = 1 - 2 * (y * y + z * z);
            double eulerX = Math.asin(Math.max(-1, Math.min(1, -m23)));
            double eulerY;
            double eulerZ;
            if (Math.abs(m23) < 0.9999999) {
                eulerY = Math.atan2(m13, m33);
                eulerZ = Math.atan2(m21, m22);
            } else {
                eulerY = Math.atan2(-m31, m11);
                eulerZ = 0;
            }
            return new Vec3(-Math.toDegrees(eulerX), -Math.toDegrees(eulerY), Math.toDegrees(eulerZ));
        }

        private static Vec3 cross(Vec3 left, Vec3 right) {
            return new Vec3(
                    left.y() * right.z() - left.z() * right.y(),
                    left.z() * right.x() - left.x() * right.z(),
                    left.x() * right.y() - left.y() * right.x()
            );
        }
    }
}