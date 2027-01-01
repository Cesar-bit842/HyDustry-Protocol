package Hytale.Modification.hydustryprotocol.translators.Items;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ItemsTranslatorTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void bakesModelTintPerItemWithoutReusingAnotherBlocksColor() throws IOException {
        Path common = Files.createDirectory(temporaryDirectory.resolve("Common"));
        Path blocks = Files.createDirectories(common.resolve("Blocks"));
        Path output = Files.createDirectory(temporaryDirectory.resolve("output"));
        BufferedImage neutral = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        neutral.setRGB(0, 0, 0xff808080);
        ImageIO.write(neutral, "png", blocks.resolve("Crystal_Red.png").toFile());

        JsonObject exampleBlock = JsonParser.parseString("""
                {
                  "CustomModelTexture": [{"Texture": "Blocks/Crystal_Red.png"}],
                  "Tint": ["#ff0000"],
                  "TintUp": ["#ffffff"],
                  "TintDown": ["#ffffff"],
                  "TintNorth": ["#ffffff"],
                  "TintSouth": ["#ffffff"],
                  "TintWest": ["#ffffff"],
                  "TintEast": ["#ffffff"],
                  "BiomeTint": 1,
                  "TextureComputedColor": "#9A4635"
                }
                """).getAsJsonObject();
        Map<String, String> atlas = new TreeMap<>();
        Set<String> copied = new HashSet<>();
        Set<String> tinted = new HashSet<>();
        Set<String> missing = new HashSet<>();

        ItemsTranslator.bakeBlockTints(exampleBlock, new JsonObject(), "plant_bush_crystal",
                common, output, atlas, copied, tinted, missing);

        String redAtlasPath = atlas.get("hydustryprotocol_plant_bush_crystal_blocks_crystal_red_tint_model_ff0000");
        assertTrue(redAtlasPath != null);
        BufferedImage red = ImageIO.read(output.resolve(redAtlasPath + ".png").toFile());
        assertEquals(0xff800000, red.getRGB(0, 0));

        JsonObject greenBlock = exampleBlock.deepCopy();
        greenBlock.add("Tint", JsonParser.parseString("[\"#00ff00\"]"));
        ItemsTranslator.bakeBlockTints(greenBlock, new JsonObject(), "plant_bush_green",
                common, output, atlas, copied, tinted, missing);

        String greenAtlasPath = atlas.get("hydustryprotocol_plant_bush_green_blocks_crystal_red_tint_model_00ff00");
        assertTrue(greenAtlasPath != null);
        BufferedImage green = ImageIO.read(output.resolve(greenAtlasPath + ".png").toFile());
        assertEquals(0xff008000, green.getRGB(0, 0));
        assertNotEquals(redAtlasPath, greenAtlasPath);
        assertTrue(missing.isEmpty());
    }
}
