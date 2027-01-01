package Hytale.Modification.hydustryprotocol.translators.Blocks;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class BlocksTranslatorTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void removesOnlyUnpackedGeneratedPackDirectories() throws IOException {
        Path itemsDirectory = Files.createDirectory(temporaryDirectory.resolve("Hytale Items"));
        Path blocksDirectory = Files.createDirectory(temporaryDirectory.resolve("Hytale Blocks"));
        Path unrelatedDirectory = Files.createDirectory(temporaryDirectory.resolve("server"));
        Files.createFile(itemsDirectory.resolve("manifest.json"));
        Files.createFile(blocksDirectory.resolve("manifest.json"));
        Files.createFile(blocksDirectory.resolve("hydustryprotocol_block_registry.json"));
        Path itemsArchive = Files.createFile(temporaryDirectory.resolve("Hytale Items.mcpack"));
        Path blocksArchive = Files.createFile(temporaryDirectory.resolve("Hytale Blocks.mcpack"));

        BlocksTranslator.removeLoosePackDirectories(temporaryDirectory);

        assertFalse(Files.exists(itemsDirectory));
        assertFalse(Files.exists(blocksDirectory));
        assertTrue(Files.isRegularFile(itemsArchive));
        assertTrue(Files.isRegularFile(blocksArchive));
        assertTrue(Files.isDirectory(unrelatedDirectory));
    }

    @Test
    void selectsTintedTextureKeyForTheMatchingBlock() {
        Map<String, String> textureKeysByPath = Map.of(
                "textures/hytale/tinted/ff0000/plain/Blocks/Crystal_Red",
                "hydustryprotocol_plant_bush_crystal_blocks_crystal_red_tint_model_ff0000",
                "textures/hytale/tinted/00ff00/plain/Blocks/Crystal_Red",
                "hydustryprotocol_plant_bush_green_blocks_crystal_red_tint_model_00ff00"
        );

        assertEquals(
                "hydustryprotocol_plant_bush_crystal_blocks_crystal_red_tint_model_ff0000",
                BlocksTranslator.findTintedTextureKey(
                        "Plant_Bush_Crystal", "Blocks/Crystal_Red.png", "model", textureKeysByPath)
        );
        assertEquals(
                "hydustryprotocol_plant_bush_green_blocks_crystal_red_tint_model_00ff00",
                BlocksTranslator.findTintedTextureKey(
                        "Plant_Bush_Green", "Blocks/Crystal_Red.png", "model", textureKeysByPath)
        );
    }
}
