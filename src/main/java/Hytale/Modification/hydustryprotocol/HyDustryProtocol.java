package Hytale.Modification.hydustryprotocol;

import Hytale.Modification.hydustryprotocol.config.HyDustryConfig;
import Hytale.Modification.hydustryprotocol.network.bedrock.BedrockGateway;
import Hytale.Modification.hydustryprotocol.translators.Blocks.BlocksTranslator;
import Hytale.Modification.hydustryprotocol.translators.Items.ItemsTranslator;
import com.hypixel.hytale.logger.HytaleLogger;
import com.hypixel.hytale.protocol.Packet;
import com.hypixel.hytale.protocol.packets.inventory.SmartMoveItemStack;
import com.hypixel.hytale.server.core.io.adapter.PacketAdapters;
import com.hypixel.hytale.server.core.plugin.JavaPlugin;
import com.hypixel.hytale.server.core.plugin.JavaPluginInit;
import com.hypixel.hytale.server.core.util.Config;

import javax.annotation.Nonnull;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class HyDustryProtocol extends JavaPlugin {

    public static final HytaleLogger LOGGER = HytaleLogger.forEnclosingClass();
    public static Path HytaleAssetsZipPath;
    private final Config<HyDustryConfig> config = withConfig("config", HyDustryConfig.CODEC);
    private BedrockGateway bedrockGateway;
    private Path resourcePacksDirectory;

    public HyDustryProtocol(@Nonnull JavaPluginInit init) {
        super(init);
    }


    private static Path resolveAssetsZipPath() {
        Optional<String> value = ProcessHandle.current().info().arguments()
                .flatMap(HyDustryProtocol::findAssetsArgument)
                .or(() -> Optional.ofNullable(findAssetsArgument(System.getProperty("sun.java.command", ""))));
        if (value.isEmpty() || value.get().isBlank()) {
            return null;
        }

        Path assetsPath;
        try {
            assetsPath = Path.of(value.get()).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            LOGGER.atSevere().log("The active --assets path is invalid: " + e.getMessage());
            return null;
        }
        if (!Files.isRegularFile(assetsPath)) {
            LOGGER.atSevere().log("The active --assets path is not a file: " + assetsPath);
            return null;
        }
        return assetsPath;
    }

    private static Optional<String> findAssetsArgument(String[] arguments) {
        for (int i = 0; i < arguments.length; i++) {
            if (arguments[i].startsWith("--assets=")) {
                return Optional.of(arguments[i].substring("--assets=".length()));
            }
            if (arguments[i].equals("--assets") && i + 1 < arguments.length) {
                return Optional.of(arguments[i + 1]);
            }
        }
        return Optional.empty();
    }

    private static String findAssetsArgument(String commandLine) {
        Matcher matcher = Pattern.compile(
                "(?:^|\\s)--assets(?:=|\\s+)(?:\"([^\"]+)\"|'([^']+)'|(.+?))(?=\\s+--|$)"
        ).matcher(commandLine);
        if (!matcher.find()) {
            return null;
        }
        for (int group = 1; group <= 3; group++) {
            if (matcher.group(group) != null) {
                return matcher.group(group).trim();
            }
        }
        return null;
    }
 
    @Override
    protected void setup() { 
        LOGGER.atInfo().log("Setting up HyDustryProtocol");
        HytaleAssetsZipPath = resolveAssetsZipPath();
        if (HytaleAssetsZipPath == null) {
            LOGGER.atInfo().log(
                    "WARNING: Could not read the active --assets path; the plugin will continue without it"
            );
        } else {
            LOGGER.atInfo().log("Resolved active Hytale Assets.zip: " + HytaleAssetsZipPath);
        }
        config.save();

        Path modDirectory = getDataDirectory().toAbsolutePath().normalize();
        resourcePacksDirectory = modDirectory.resolve("resource_packs").normalize();
        if (!resourcePacksDirectory.startsWith(modDirectory)) {
            throw new IllegalStateException("Resource packs directory must stay inside the mod directory");
        }

        try {
            Files.createDirectories(resourcePacksDirectory);
        } catch (IOException e) {
            LOGGER.atSevere().log("Failed to create Bedrock resource pack directory: " + e.getMessage());
            throw new IllegalStateException("Failed to create resource packs directory: " + resourcePacksDirectory, e);
        }

        ItemsTranslator.initialize(HytaleAssetsZipPath, modDirectory, resourcePacksDirectory, LOGGER);
    }

    @Override
    protected void start() {
        LOGGER.atInfo().log("Starting HyDustryProtocol");

        HyDustryConfig currentConfig = config.get();
        BlocksTranslator.initialize(resourcePacksDirectory, LOGGER);

        LOGGER.atInfo().log("Bedrock resource pack directory: " + resourcePacksDirectory);
        bedrockGateway = new BedrockGateway(currentConfig, resourcePacksDirectory);
        bedrockGateway.start();
        if (currentConfig.isValidateMcpackFiles()) {
            try {
                BlocksTranslator.removeLoosePackDirectories(resourcePacksDirectory);
                LOGGER.atInfo().log("Removed unpacked Hytale Items and Hytale Blocks pack directories");
            } catch (IOException e) {
                LOGGER.atSevere().log("Failed to remove unpacked Bedrock resource pack directories: " + e.getMessage());
                throw new IllegalStateException("Failed to remove unpacked Bedrock resource pack directories", e);
            }
        } else {
            LOGGER.atInfo().log(
                    "ValidateMcpackFiles is disabled; keeping unpacked pack directories for faster future startups"
            );
        }
    }

    @Override
    protected void shutdown() {
        LOGGER.atInfo().log("Shutting down HyDustryProtocol");
        if (bedrockGateway != null) {
            bedrockGateway.shutdown();
        }
    }

}