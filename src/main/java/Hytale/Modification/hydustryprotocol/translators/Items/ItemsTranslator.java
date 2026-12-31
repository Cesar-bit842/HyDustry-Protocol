package Hytale.Modification.hydustryprotocol.translators.Items;

import Hytale.Modification.hydustryprotocol.translators.Models.ModelsTranslator;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.hypixel.hytale.logger.HytaleLogger;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.HashMap;
import javax.imageio.ImageIO;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

public final class ItemsTranslator {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final String PACK_NAME = "Hytale Items";

    private ItemsTranslator() {
    }

    public static void initialize(
            Path assetsArchive,
            Path modDirectory,
            Path resourcePacksDirectory,
            HytaleLogger logger
    ) {
        Path serverAssets = modDirectory.resolve("server").toAbsolutePath().normalize();
        Path packDirectory = resourcePacksDirectory.resolve(PACK_NAME).toAbsolutePath().normalize();
        Path packArchive = resourcePacksDirectory.resolve(PACK_NAME + ".mcpack").toAbsolutePath().normalize();
        Path normalizedModDirectory = modDirectory.toAbsolutePath().normalize();
        Path normalizedResourcePacks = resourcePacksDirectory.toAbsolutePath().normalize();

        if (!serverAssets.startsWith(normalizedModDirectory)
                || !packDirectory.startsWith(normalizedResourcePacks)
                || !packArchive.startsWith(normalizedResourcePacks)) {
            throw new IllegalStateException("Generated asset paths must stay inside the mod data directory");
        }

        try {
            extractServerAssetsIfMissing(assetsArchive, serverAssets, normalizedModDirectory);
            if (Files.exists(packDirectory)) {
                if (!Files.isDirectory(packDirectory)) {
                    throw new IOException("The Hytale Items path is not a directory: " + packDirectory);
                }
                if (!Files.isRegularFile(packArchive)) {
                    throw new IOException("The Hytale Items folder has no matching .mcpack archive: " + packArchive);
                }
                logger.atInfo().log("Hytale Items already exists; skipping asset translation");
                return;
            }
            if (Files.exists(packArchive)) {
                throw new IOException("The Hytale Items .mcpack already exists without its source folder: " + packArchive);
            }

            Files.createDirectories(normalizedResourcePacks);
            Path stagingDirectory = Files.createTempDirectory(normalizedResourcePacks, ".hytale-items-");
            Path stagingArchive = null;
            IOException failure = null;
            try {
                stagingArchive = Files.createTempFile(normalizedResourcePacks, ".hytale-items-", ".mcpack.tmp");
                TranslationResult result = translateTextures(serverAssets, stagingDirectory, logger);
                if (result.copiedTextures() == 0) {
                    throw new IOException("No supported Hytale item or block textures were found in " + serverAssets);
                }
                ModelsTranslator.TranslationResult modelResult =
                        ModelsTranslator.translate(serverAssets, stagingDirectory, logger);
                writeManifest(stagingDirectory);
                writeTextureAtlases(stagingDirectory, result);
                createMcpack(stagingDirectory, stagingArchive);

                moveNew(stagingDirectory, packDirectory);
                try {
                    moveNew(stagingArchive, packArchive);
                } catch (IOException e) {
                    try {
                        deleteRecursively(packDirectory);
                    } catch (IOException cleanupFailure) {
                        e.addSuppressed(cleanupFailure);
                    }
                    throw e;
                }
                logger.atInfo().log(
                        "Generated Hytale Items Bedrock resource pack with "
                                + result.itemTextureCount() + " item icons, "
                                + result.blockTextureCount() + " block textures, and "
                                + result.copiedTextures() + " PNG files, plus "
                                + modelResult.modelCount() + " Bedrock block geometries"
                );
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
            logger.atSevere().log("Failed to generate Hytale Items resource pack: " + e.getMessage());
            throw new IllegalStateException("Failed to generate Hytale Items resource pack", e);
        }
    }

    private static void extractServerAssetsIfMissing(Path archive, Path destination, Path modDirectory)
            throws IOException {
        if (Files.exists(destination)) {
            if (!Files.isDirectory(destination)) {
                throw new IOException("The server assets path is not a directory: " + destination);
            }
            return;
        }
        if (archive == null || !Files.isRegularFile(archive)) {
            throw new IOException("The active Hytale Assets.zip is unavailable; cannot initialize " + destination);
        }

        Path stagingDirectory = Files.createTempDirectory(modDirectory, ".server-assets-");
        IOException failure = null;
        try {
            extractArchive(archive, stagingDirectory);
            moveNew(stagingDirectory, destination);
        } catch (IOException e) {
            failure = e;
            throw e;
        } finally {
            try {
                deleteRecursively(stagingDirectory);
            } catch (IOException cleanupFailure) {
                if (failure != null) {
                    failure.addSuppressed(cleanupFailure);
                } else {
                    throw cleanupFailure;
                }
            }
        }
    }

    private static void extractArchive(Path archive, Path destination) throws IOException {
        Path root = destination.toAbsolutePath().normalize();
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String entryName = entry.getName().replace('\\', '/');
                Path relative;
                try {
                    relative = Path.of(entryName);
                } catch (InvalidPathException e) {
                    throw new IOException("Assets.zip contains an invalid entry path: " + entryName, e);
                }
                if (relative.isAbsolute()) {
                    throw new IOException("Assets.zip contains an absolute entry path: " + entryName);
                }
                Path output = root.resolve(relative).normalize();
                if (!output.startsWith(root)) {
                    throw new IOException("Assets.zip contains an unsafe entry path: " + entryName);
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(output);
                    continue;
                }
                Files.createDirectories(output.getParent());
                try (InputStream input = zip.getInputStream(entry)) {
                    Files.copy(input, output, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private static TranslationResult translateTextures(
            Path serverAssets,
            Path outputDirectory,
            HytaleLogger logger
    ) throws IOException {
        Path itemsDirectory = serverAssets.resolve(Path.of("Server", "Item", "Items"));
        Path commonDirectory = serverAssets.resolve(Path.of("Common"));
        if (!Files.isDirectory(itemsDirectory) || !Files.isDirectory(commonDirectory)) {
            throw new IOException("Assets.zip is missing Server/Item/Items or Common");
        }

        Map<String, String> itemTextures = new TreeMap<>();
        Map<String, String> blockTextures = new TreeMap<>();
        Set<String> copiedTextures = new TreeSet<>();
        Set<String> missingTextures = new TreeSet<>();
        Set<String> tintedTextures = new TreeSet<>();

        Map<String, JsonObject> itemsById = new TreeMap<>();
        // "Parent" values are bare item ids (e.g. Wood_Oak_Branch_Long),
        // while itemsById keys are lowercased relative paths, so parent
        // lookups against itemsById never matched. Index by file name too.
        Map<String, JsonObject> itemsByBareId = new TreeMap<>();
        Map<String, Path> itemFiles = new TreeMap<>();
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
            String itemId = entry.getKey();
            JsonObject item = resolveParent(entry.getValue(), itemsByBareId, new TreeSet<>());
            {
                JsonElement icon = item.get("Icon");
                if (icon != null && icon.isJsonPrimitive() && icon.getAsJsonPrimitive().isString()) {
                    addTexture(icon.getAsString(), "hydustryprotocol_" + itemId, commonDirectory,
                            outputDirectory, itemTextures, copiedTextures, missingTextures);
                }

                JsonElement itemTexture = item.get("Texture");
                if (itemTexture != null && itemTexture.isJsonPrimitive()
                        && itemTexture.getAsJsonPrimitive().isString()) {
                    addTexture(itemTexture.getAsString(), "hydustryprotocol_" + itemId + "_texture",
                            commonDirectory, outputDirectory, itemTextures, copiedTextures, missingTextures);
                }

                JsonElement blockType = item.get("BlockType");
                if (blockType != null && blockType.isJsonObject()) {
                    // Bake Hytale tints into grayscale (_GS) textures and side
                    // masks first, so plain copies cannot overwrite them.
                    bakeBlockTints(blockType.getAsJsonObject(), item, itemId, commonDirectory,
                            outputDirectory, blockTextures, copiedTextures, tintedTextures,
                            missingTextures, logger);
                    Set<String> references = new TreeSet<>();
                    collectPngPaths(blockType, references);
                    for (String reference : references) {
                        addTexture(reference, "hydustryprotocol_" + itemId + "_" + textureIdentifier(reference),
                                commonDirectory, outputDirectory, blockTextures, copiedTextures, missingTextures);
                    }
                }
            }
        }

        if (!missingTextures.isEmpty()) {
            logger.atWarning().log("Skipped " + missingTextures.size()
                    + " Hytale texture reference(s) that were missing or outside Common");
        }
        return new TranslationResult(itemTextures, blockTextures, copiedTextures.size());
    }

    /**
     * Hytale grayscale textures (suffix _GS) are tinted at runtime from the
     * BlockType Tint/TintUp/... colors, and side faces get a tinted
     * TextureSideMask composited over them. Bedrock knows none of that, so
     * bake the tint into the generated PNGs.
     */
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

    private static void bakeBlockTints(
            JsonObject blockType,
            JsonObject item,
            String itemId,
            Path commonDirectory,
            Path outputDirectory,
            Map<String, String> blockTextures,
            Set<String> copiedTextures,
            Set<String> tintedTextures,
            Set<String> missingTextures,
            HytaleLogger logger
    ) throws IOException {
        Integer tintAll = firstTint(blockType, "Tint");
        if (tintAll == null) {
            tintAll = firstTint(item, "Tint");
        }
        Map<String, Integer> tintByFace = new HashMap<>();
        for (String face : new String[]{"Up", "Down", "North", "South", "East", "West"}) {
            Integer tint = firstTint(blockType, "Tint" + face);
            tintByFace.put(face, tint != null ? tint : tintAll);
        }
        Integer sideTint = tintByFace.get("Up") != null ? tintByFace.get("Up") : tintAll;
        // Blocks with only BiomeTint (no explicit Tint color) still use
        // grayscale textures; fall back to a default grass/foliage color so
        // they do not render white.
        boolean biomeTinted = blockType.has("BiomeTintUp") || blockType.has("BiomeTint")
                || blockType.has("BiomeTintDown") || blockType.has("BiomeTintNorth")
                || blockType.has("BiomeTintSouth") || blockType.has("BiomeTintEast")
                || blockType.has("BiomeTintWest");
        Integer fallbackTint = biomeTinted ? 0x67b62d : null;

        JsonElement textures = blockType.get("Textures");
        if (textures != null && textures.isJsonArray()) {
            for (JsonElement entry : textures.getAsJsonArray()) {
                if (!entry.isJsonObject()) {
                    continue;
                }
                JsonObject faces = entry.getAsJsonObject();
                for (String face : new String[]{"Up", "Down", "North", "South", "East", "West"}) {
                    String reference = stringValue(faces.get(face));
                    Integer tint = tintByFace.get(face);
                    if (reference != null && (tint != null || fallbackTint != null)
                            && (isGrayscale(reference) || tint != null)) {
                        if (tint == null) {
                            tint = fallbackTint;
                        }
                        addTintedTexture(reference, tint, null, itemId, commonDirectory,
                                outputDirectory, blockTextures, copiedTextures, tintedTextures,
                                missingTextures, logger);
                    }
                }
                String sides = stringValue(faces.get("Sides"));
                if (sides != null && (sideTint != null || fallbackTint != null)
                        && isGrayscale(sides)) {
                    if (sideTint == null) {
                        sideTint = fallbackTint;
                    }
                    addTintedTexture(sides, sideTint, null, itemId, commonDirectory,
                            outputDirectory, blockTextures, copiedTextures, tintedTextures,
                            missingTextures, logger);
                }
                String all = stringValue(faces.get("All"));
                if (all != null && (tintAll != null || fallbackTint != null)
                        && (isGrayscale(all) || tintAll != null)) {
                    if (tintAll == null) {
                        tintAll = fallbackTint;
                    }
                    addTintedTexture(all, tintAll, null, itemId, commonDirectory,
                            outputDirectory, blockTextures, copiedTextures, tintedTextures,
                            missingTextures, logger);
                }
                // Side mask: composite the tinted mask over the side texture.
                String mask = stringValue(blockType.get("TextureSideMask"));
                if (mask != null && sides != null && sideTint != null) {
                    addTintedTexture(sides, sideTint, mask, itemId, commonDirectory,
                            outputDirectory, blockTextures, copiedTextures, tintedTextures,
                            missingTextures, logger);
                }
            }
        }

        // Model textures are tinted whenever the block carries a Tint, even
        // when the texture name has no _GS suffix (e.g. tall grass uses
        // Dense_Tall_4Rows_Texture.png with Tint ["#67b62d"]).
        if (tintAll != null) {
            Set<String> modelTextures = new TreeSet<>();
            collectPngPaths(blockType.get("CustomModelTexture"), modelTextures);
            for (String reference : modelTextures) {
                addTintedTexture(reference, tintAll, null, itemId, commonDirectory,
                        outputDirectory, blockTextures, copiedTextures, tintedTextures,
                        missingTextures, logger);
            }
        }

        // Any remaining grayscale texture referenced by this block (plants
        // and tall grass often carry no Tint/BiomeTint fields at all) gets
        // the fallback tint so it does not render white.
        Set<String> grayscaleReferences = new TreeSet<>();
        collectPngPaths(blockType, grayscaleReferences);
        for (String reference : grayscaleReferences) {
            if (isGrayscale(reference)) {
                addTintedTexture(reference, tintAll != null ? tintAll : 0x67b62d,
                        null, itemId, commonDirectory,
                        outputDirectory, blockTextures, copiedTextures, tintedTextures,
                        missingTextures, logger);
            }
        }

        // Model textures with a generic tint.
        JsonElement modelTexture = blockType.get("CustomModelTexture");
        if (modelTexture != null && modelTexture.isJsonArray() && tintAll != null) {
            for (JsonElement entry : modelTexture.getAsJsonArray()) {
                String reference = entry.isJsonObject()
                        ? stringValue(entry.getAsJsonObject().get("Texture"))
                        : stringValue(entry);
                if (reference != null && isGrayscale(reference)) {
                    addTintedTexture(reference, tintAll, null, itemId, commonDirectory,
                            outputDirectory, blockTextures, copiedTextures, tintedTextures,
                            missingTextures, logger);
                }
            }
        }
    }

    private static void addTintedTexture(
            String reference,
            int tintRgb,
            String maskReference,
            String itemId,
            Path commonDirectory,
            Path outputDirectory,
            Map<String, String> blockTextures,
            Set<String> copiedTextures,
            Set<String> tintedTextures,
            Set<String> missingTextures,
            HytaleLogger logger
    ) throws IOException {
        TextureFile texture = resolveTexture(commonDirectory, reference);
        if (texture == null) {
            missingTextures.add(reference);
            return;
        }
        String outputPath = "textures/hytale/" + texture.relativePath().replace('\\', '/');
        String jobKey = outputPath + "|" + tintRgb + "|" + maskReference;
        if (!tintedTextures.add(jobKey)) {
            return;
        }
        if (tintedTextures.stream().anyMatch(job -> job.startsWith(outputPath + "|")
                && !job.equals(jobKey))) {
            logger.atWarning().log(
                    "Texture " + reference + " is tinted differently by multiple blocks; "
                            + "keeping the first baked tint"
            );
            return;
        }

        BufferedImage base = ImageIO.read(texture.file().toFile());
        if (base == null) {
            missingTextures.add(reference);
            return;
        }
        BufferedImage result = new BufferedImage(
                base.getWidth(), base.getHeight(), BufferedImage.TYPE_INT_ARGB);
        int tintR = (tintRgb >> 16) & 0xff;
        int tintG = (tintRgb >> 8) & 0xff;
        int tintB = tintRgb & 0xff;

        if (maskReference == null) {
            for (int y = 0; y < base.getHeight(); y++) {
                for (int x = 0; x < base.getWidth(); x++) {
                    int argb = base.getRGB(x, y);
                    int a = (argb >>> 24) & 0xff;
                    int r = ((argb >> 16) & 0xff) * tintR / 255;
                    int g = ((argb >> 8) & 0xff) * tintG / 255;
                    int b = (argb & 0xff) * tintB / 255;
                    result.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | b);
                }
            }
        } else {
            TextureFile maskFile = resolveTexture(commonDirectory, maskReference);
            BufferedImage mask = maskFile == null ? null : ImageIO.read(maskFile.file().toFile());
            if (mask == null) {
                missingTextures.add(maskReference);
                return;
            }
            for (int y = 0; y < base.getHeight(); y++) {
                for (int x = 0; x < base.getWidth(); x++) {
                    int argb = base.getRGB(x, y);
                    int a = (argb >>> 24) & 0xff;
                    int r = (argb >> 16) & 0xff;
                    int g = (argb >> 8) & 0xff;
                    int b = argb & 0xff;
                    int mx = Math.min(x, mask.getWidth() - 1);
                    int my = Math.min(y, mask.getHeight() - 1);
                    int maskArgb = mask.getRGB(mx, my);
                    int maskAlpha = (maskArgb >>> 24) & 0xff;
                    int maskGray = (((maskArgb >> 16) & 0xff)
                            + ((maskArgb >> 8) & 0xff) + (maskArgb & 0xff)) / 3;
                    double intensity = (maskAlpha / 255.0) * (maskGray / 255.0);
                    int outR = (int) Math.round(r * (1 - intensity)
                            + maskGray * tintR / 255.0 * intensity);
                    int outG = (int) Math.round(g * (1 - intensity)
                            + maskGray * tintG / 255.0 * intensity);
                    int outB = (int) Math.round(b * (1 - intensity)
                            + maskGray * tintB / 255.0 * intensity);
                    result.setRGB(x, y, (a << 24) | (outR << 16) | (outG << 8) | outB);
                }
            }
        }

        Path target = outputDirectory.resolve(outputPath).normalize();
        if (!target.startsWith(outputDirectory.toAbsolutePath().normalize())) {
            throw new IOException("Texture destination escaped the resource pack: " + reference);
        }
        Files.createDirectories(target.getParent());
        if (!ImageIO.write(alphaBled(result), "png", target.toFile())) {
            throw new IOException("Could not write tinted texture " + target);
        }
        copiedTextures.add(outputPath);
        String atlasPath = outputPath.substring(0, outputPath.length() - ".png".length());
        String key = "hydustryprotocol_" + itemId + "_" + textureIdentifier(reference);
        blockTextures.put(uniqueKey(blockTextures, key, atlasPath), atlasPath);
    }

    private static Integer firstTint(JsonObject blockType, String field) {
        JsonElement element = blockType.get(field);
        if (element == null) {
            return null;
        }
        // Tint may be a single hex string or an array of them.
        String value = element.isJsonArray()
                ? (element.getAsJsonArray().isEmpty()
                        ? null
                        : stringValue(element.getAsJsonArray().get(0)))
                : stringValue(element);
        if (value == null) {
            return null;
        }
        String hex = value.trim();
        if (hex.startsWith("#")) {
            hex = hex.substring(1);
        }
        try {
            return Integer.parseInt(hex, 16) & 0xffffff;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean isGrayscale(String reference) {
        String name = reference.replace('\\', '/').toLowerCase(Locale.ROOT);
        return name.contains("_gs.") || name.contains("_gs_") || name.endsWith("_gs");
    }

    private static String stringValue(JsonElement element) {
        return element != null && element.isJsonPrimitive()
                && element.getAsJsonPrimitive().isString()
                ? element.getAsString()
                : null;
    }

    private static void collectPngPaths(JsonElement element, Set<String> references) {
        if (element == null) {
            return;
        }
        if (element.isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : element.getAsJsonObject().entrySet()) {
                collectPngPaths(entry.getValue(), references);
            }
        } else if (element.isJsonArray()) {
            for (JsonElement child : element.getAsJsonArray()) {
                collectPngPaths(child, references);
            }
        } else if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
            String value = element.getAsString();
            if (value.toLowerCase(Locale.ROOT).endsWith(".png")) {
                references.add(value);
            }
        }
    }

    private static void addTexture(
            String reference,
            String key,
            Path commonDirectory,
            Path outputDirectory,
            Map<String, String> atlas,
            Set<String> copiedTextures,
            Set<String> missingTextures
    ) throws IOException {
        TextureFile texture = resolveTexture(commonDirectory, reference);
        if (texture == null) {
            missingTextures.add(reference);
            return;
        }

        String outputPath = "textures/hytale/" + texture.relativePath().replace('\\', '/');
        Path target = outputDirectory.resolve(outputPath).normalize();
        if (!target.startsWith(outputDirectory.toAbsolutePath().normalize())) {
            throw new IOException("Texture destination escaped the resource pack: " + reference);
        }
        if (copiedTextures.add(outputPath)) {
            Files.createDirectories(target.getParent());
            // Every texture, not only foliage-named ones: any plant/leaf
            // material switches to opaque at distance, and textures whose
            // path lacks those words kept black or white RGB in their
            // transparent pixels, showing as dark or white silhouettes.
            writeAlphaBled(texture.file(), target);
        }
        String atlasPath = outputPath.substring(0, outputPath.length() - ".png".length());
        String uniqueKey = uniqueKey(atlas, key, atlasPath);
        atlas.put(uniqueKey, atlasPath);
    }

    /**
     * Fills fully transparent pixels with the average opaque color, keeping
     * alpha at 0. Near render is unchanged; the opaque-at-distance render
     * (alpha_test_to_opaque) shows the fill instead of the black or white
     * RGB Hytale leaves in transparent pixels.
     */
    private static BufferedImage alphaBled(BufferedImage image) {
        long sumR = 0;
        long sumG = 0;
        long sumB = 0;
        long count = 0;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int argb = image.getRGB(x, y);
                if (((argb >>> 24) & 0xff) > 0) {
                    sumR += (argb >> 16) & 0xff;
                    sumG += (argb >> 8) & 0xff;
                    sumB += argb & 0xff;
                    count++;
                }
            }
        }
        if (count == 0) {
            return image;
        }
        int fill = (int) (sumR / count) << 16 | (int) (sumG / count) << 8 | (int) (sumB / count);
        BufferedImage result = new BufferedImage(
                image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int argb = image.getRGB(x, y);
                int alpha = (argb >>> 24) & 0xff;
                result.setRGB(x, y, alpha == 0 ? fill : argb);
            }
        }
        return result;
    }

    /**
     * Transparent pixels in Hytale foliage textures carry black RGB. When
     * Bedrock renders leaves opaque at distance (alpha_test_to_opaque), those
     * pixels show as black. Fill them with the average opaque color so the
     * far render stays green.
     */
    private static void writeAlphaBled(Path source, Path target) throws IOException {
        BufferedImage image = ImageIO.read(source.toFile());
        if (image == null) {
            Files.copy(source, target);
            return;
        }
        if (!ImageIO.write(alphaBled(image), "png", target.toFile())) {
            throw new IOException("Could not write alpha-bled texture " + target);
        }
    }

    private static TextureFile resolveTexture(Path commonDirectory, String rawReference) throws IOException {
        String reference = rawReference.replace('\\', '/');
        if (reference.startsWith("Common/")) {
            reference = reference.substring("Common/".length());
        }
        Path relative;
        try {
            relative = Path.of(reference);
        } catch (InvalidPathException e) {
            return null;
        }
        if (relative.isAbsolute() || relative.startsWith("..")) {
            return null;
        }
        if (!reference.toLowerCase(Locale.ROOT).endsWith(".png")) {
            reference += ".png";
            try {
                relative = Path.of(reference);
            } catch (InvalidPathException e) {
                return null;
            }
        }

        Path normalizedCommon = commonDirectory.toAbsolutePath().normalize();
        Path source = normalizedCommon.resolve(relative).normalize();
        if (!source.startsWith(normalizedCommon) || !Files.isRegularFile(source)) {
            return null;
        }
        return new TextureFile(source, relative.toString());
    }

    private static String uniqueKey(Map<String, String> existing, String key, String texturePath) {
        String candidate = key;
        int suffix = 2;
        while (existing.containsKey(candidate) && !existing.get(candidate).equals(texturePath)) {
            candidate = key + "_" + suffix++;
        }
        return candidate;
    }

    private static String assetIdentifier(Path relativeJsonPath) {
        String value = relativeJsonPath.toString().replace('\\', '/');
        value = value.substring(0, value.length() - ".json".length());
        return value.replaceAll("[^A-Za-z0-9]+", "_").toLowerCase(Locale.ROOT);
    }

    private static String textureIdentifier(String reference) {
        return reference.replace('\\', '/')
                .replaceAll("(?i)\\.png$", "")
                .replaceAll("[^A-Za-z0-9]+", "_")
                .toLowerCase(Locale.ROOT);
    }

    private static void writeManifest(Path directory) throws IOException {
        UUID packId = UUID.randomUUID();
        UUID moduleId = UUID.randomUUID();
        JsonObject header = new JsonObject();
        header.addProperty("name", PACK_NAME);
        header.addProperty("description", "Hytale block textures and geometry");
        header.addProperty("uuid", packId.toString());
        header.add("version", version());
        header.add("min_engine_version", version(1, 21, 0));

        JsonObject module = new JsonObject();
        module.addProperty("description", "Hytale texture atlases and block geometry");
        module.addProperty("type", "resources");
        module.addProperty("uuid", moduleId.toString());
        module.add("version", version());

        JsonObject manifest = new JsonObject();
        manifest.addProperty("format_version", 2);
        manifest.add("header", header);
        JsonArray modules = new JsonArray();
        modules.add(module);
        manifest.add("modules", modules);
        writeJson(directory.resolve("manifest.json"), manifest);
    }

    private static JsonArray version() {
        return version(1, 0, 0);
    }

    private static JsonArray version(int major, int minor, int patch) {
        JsonArray version = new JsonArray();
        version.add(major);
        version.add(minor);
        version.add(patch);
        return version;
    }

    private static void writeTextureAtlases(Path directory, TranslationResult result) throws IOException {
        JsonObject itemAtlas = new JsonObject();
        itemAtlas.addProperty("resource_pack_name", PACK_NAME);
        itemAtlas.addProperty("texture_name", "atlas.items");
        itemAtlas.add("texture_data", textureData(result.itemTextures()));
        writeJson(directory.resolve(Path.of("textures", "item_texture.json")), itemAtlas);

        JsonObject blockAtlas = new JsonObject();
        blockAtlas.addProperty("resource_pack_name", PACK_NAME);
        blockAtlas.addProperty("texture_name", "atlas.terrain");
        blockAtlas.add("texture_data", textureData(result.blockTextures()));
        writeJson(directory.resolve(Path.of("textures", "terrain_texture.json")), blockAtlas);
    }

    private static JsonObject textureData(Map<String, String> textures) {
        JsonObject textureData = new JsonObject();
        for (Map.Entry<String, String> texture : textures.entrySet()) {
            JsonObject entry = new JsonObject();
            entry.addProperty("textures", texture.getValue());
            textureData.add(texture.getKey(), entry);
        }
        return textureData;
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
                String entryName = root.relativize(file).toString().replace('\\', '/');
                zip.putNextEntry(new ZipEntry(entryName));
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

    private record TextureFile(Path file, String relativePath) {
    }

    private record TranslationResult(Map<String, String> itemTextures, Map<String, String> blockTextures,
                                     int copiedTextures) {
        private int itemTextureCount() {
            return itemTextures.size();
        }

        private int blockTextureCount() {
            return blockTextures.size();
        }
    }
}
