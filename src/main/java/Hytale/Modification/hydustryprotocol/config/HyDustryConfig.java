package Hytale.Modification.hydustryprotocol.config;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;

public final class HyDustryConfig {
    public static final BuilderCodec<HyDustryConfig> CODEC = BuilderCodec.builder(HyDustryConfig.class, HyDustryConfig::new)
            .append(new KeyedCodec<>("BedrockPort", Codec.INTEGER),
                    (config, value) -> config.bedrockPort = value,
                    config -> config.bedrockPort).add()
            .append(new KeyedCodec<>("PlayerPrefix", Codec.STRING),
                    (config, value) -> config.playerPrefix = value,
                    config -> config.playerPrefix).add()
            .append(new KeyedCodec<>("HytalePrefix", Codec.STRING),
                    (config, value) -> config.hytalePrefix = value,
                    config -> config.hytalePrefix).add()
            .append(new KeyedCodec<>("ServerName", Codec.STRING),
                    (config, value) -> config.serverName = value,
                    config -> config.serverName).add()
            .append(new KeyedCodec<>("ServerInfo", Codec.STRING),
                    (config, value) -> config.serverInfo = value,
                    config -> config.serverInfo).add()
            .append(new KeyedCodec<>("AllowOfflineBedrock", Codec.BOOLEAN),
                    (config, value) -> config.allowOfflineBedrock = value,
                    config -> config.allowOfflineBedrock).add()
            .build();

    private int bedrockPort = 19132;
    private String playerPrefix = "[Bedrock]";
    private String hytalePrefix = "[Hytale]";
    private String serverName = "HyDustryProtocol Server";
    private String serverInfo = "Hytale Bedrock Bridge";
    private boolean allowOfflineBedrock;

    public HyDustryConfig() {
    }

    public int getBedrockPort() {
        return bedrockPort;
    }

    public String getPlayerPrefix() {
        return playerPrefix;
    }

    public String getHytalePrefix() {
        return hytalePrefix;
    }

    public String getServerName() {
        return serverName;
    }

    public String getServerInfo() {
        return serverInfo;
    }

    public boolean isAllowOfflineBedrock() {
        return allowOfflineBedrock;
    }
}
