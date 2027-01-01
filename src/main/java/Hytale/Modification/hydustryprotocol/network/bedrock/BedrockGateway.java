package Hytale.Modification.hydustryprotocol.network.bedrock;

import com.hypixel.hytale.logger.HytaleLogger;
import com.hypixel.hytale.server.core.io.netty.NettyUtil;
import Hytale.Modification.hydustryprotocol.config.HyDustryConfig;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelFuture;
import io.netty.channel.EventLoopGroup;
import org.cloudburstmc.netty.channel.nethernet.NetherNetChannelFactory;
import org.cloudburstmc.netty.channel.nethernet.signaling.NetherNetHTTPServerSignaling;
import org.cloudburstmc.netty.channel.nethernet.signaling.PongData;
import org.cloudburstmc.netty.util.nethernet.OperatorIdentity;
import org.cloudburstmc.netty.util.nethernet.TokenTrust;
import org.cloudburstmc.protocol.bedrock.BedrockPeer;
import org.cloudburstmc.protocol.bedrock.BedrockServerSession;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.codec.v2259.Bedrock_v2259;
import tel.schich.libdatachannel.LibDataChannelArchDetect;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.jose4j.lang.JoseException;

public final class BedrockGateway {
    private static final HytaleLogger LOGGER = HytaleLogger.forEnclosingClass();
    private static final int DEFAULT_MAX_PLAYERS = 20;
    static final String CONNECTION_DIAGNOSTICS_HANDLER = "hydustry-connection-diagnostics";

    private final HyDustryConfig config;
    private final Path resourcePacksDirectory;
    private final Set<BedrockConnection> onlineConnections = ConcurrentHashMap.newKeySet();
    private EventLoopGroup eventLoopGroup;
    private Channel serverChannel;
    private NetherNetHTTPServerSignaling signaling;
    private NetherNetBedrockInitializer bedrockInitializer;
    private BedrockResourcePacks resourcePacks;
    private BedrockBlockRegistry blockRegistry;

    public BedrockGateway(HyDustryConfig config, Path resourcePacksDirectory) {
        this.config = config;
        this.resourcePacksDirectory = resourcePacksDirectory;
    }

    public void start() {
        int port = config.getBedrockPort();
        if (port < 1 || port > 65535) {
            LOGGER.atSevere().log("Invalid BedrockPort configured: " + port);
            throw new IllegalArgumentException("BedrockPort must be between 1 and 65535");
        }

        LOGGER.atInfo().log("Starting Bedrock NetherNet signaling and WebRTC on port " + port);
        if (config.isAllowOfflineBedrock()) {
            LOGGER.atInfo().log(
                    "WARNING: AllowOfflineBedrock is enabled; Bedrock usernames are not trusted and can be spoofed"
            );
        }
        try {
            BedrockCodec codec = loadBedrockCodec();
            LOGGER.atInfo().log("Loading Bedrock resource packs from " + resourcePacksDirectory);
            if (!config.isValidateMcpackFiles()) {
                LOGGER.atWarning().log(
                        "ValidateMcpackFiles is disabled; cached SHA-256 values are trusted when pack size and "
                                + "timestamp match"
                );
            }
            resourcePacks = BedrockResourcePacks.load(resourcePacksDirectory, config.isValidateMcpackFiles());
            LOGGER.atInfo().log("Loaded " + resourcePacks.size() + " Bedrock resource pack(s)");
            blockRegistry = BedrockBlockRegistry.load(resourcePacksDirectory, config.isValidateMcpackFiles());
            LOGGER.atInfo().log(
                    "Using Bedrock " + codec.getMinecraftVersion()
                            + " protocol " + codec.getProtocolVersion()
            );

            initializeWebRtc();
            Path dataDirectory = resourcePacksDirectory.getParent();
            if (dataDirectory == null) {
                throw new IllegalStateException("Resource packs directory has no mod data directory");
            }
            Path netherNetDirectory = dataDirectory.resolve("nethernet");
            Files.createDirectories(netherNetDirectory);
            OperatorIdentity identity = OperatorIdentity.fromPemOrCreate(
                    netherNetDirectory.resolve("identity.pem").toFile(),
                    "HyDustryProtocol-" + serverName()
            );
            signaling = new NetherNetHTTPServerSignaling.Builder()
                    .setIdentity(identity)
                    .setTokenTrust(config.isAllowOfflineBedrock() ? TokenTrust.ANY : TokenTrust.MINECRAFT_AUTH)
                    .setStunServers(List.of("stun:stun.cloudflare.com:3478", "stun:stun.l.google.com:19302"))
                    .setIceOnLocalPort(true)
                    .setMotdProvider((host, remoteAddress, clientInfo) -> createPong(codec))
                    .build();

            eventLoopGroup = NettyUtil.getEventLoopGroup("HyDustry-NetherNet-Server");
            bedrockInitializer = new NetherNetBedrockInitializer(
                    config,
                    resourcePacks,
                    blockRegistry,
                    codec,
                    onlineConnections
            );
            ChannelFuture bind = new ServerBootstrap()
                    .group(eventLoopGroup)
                    .channelFactory(NetherNetChannelFactory.server(signaling))
                    .childHandler(bedrockInitializer)
                    .bind(new InetSocketAddress("0.0.0.0", port))
                    .sync();
            serverChannel = bind.channel();
            LOGGER.atInfo().log(
                    "Bedrock NetherNet signaling bound to TCP and WebRTC bound to UDP on "
                            + serverChannel.localAddress()
            );
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOGGER.atSevere().log("Interrupted while starting Bedrock NetherNet on port " + port);
            shutdown();
            throw new IllegalStateException("Interrupted while starting Bedrock NetherNet", e);
        } catch (IOException | GeneralSecurityException | JoseException e) {
            LOGGER.atSevere().log("Failed to initialize Bedrock NetherNet identity or data directory: " + e.getMessage());
            shutdown();
            throw new IllegalStateException("Failed to initialize Bedrock NetherNet", e);
        } catch (RuntimeException | LinkageError e) {
            LOGGER.atSevere().log(
                    "Failed to start Bedrock NetherNet on port " + port + ": "
                            + e.getClass().getSimpleName() + ": " + e.getMessage()
            );
            shutdown();
            throw e;
        }
    }

    private static void initializeWebRtc() {
        Thread thread = Thread.currentThread();
        ClassLoader previousContextClassLoader = thread.getContextClassLoader();
        try {
            thread.setContextClassLoader(BedrockGateway.class.getClassLoader());
            LibDataChannelArchDetect.initialize();
        } finally {
            thread.setContextClassLoader(previousContextClassLoader);
        }
    }

    private PongData createPong(BedrockCodec codec) {
        int playerCount = onlineConnections.size();
        return new PongData.Builder()
                .setServerName(serverName())
                .setLevelName(serverInfo())
                .setProtocol(codec.getProtocolVersion())
                .setVersion(codec.getMinecraftVersion())
                .setGameType(0)
                .setPlayerCount(playerCount)
                .setMaxPlayerCount(Math.max(DEFAULT_MAX_PLAYERS, playerCount + 1))
                .setSelfSignedAuth(config.isAllowOfflineBedrock())
                .build();
    }

    private String serverName() {
        return statusText(config.getServerName(), "HyDustryProtocol");
    }

    private String serverInfo() {
        return statusText(config.getServerInfo(), "Hytale Bedrock Bridge");
    }

    private static String statusText(String value, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        String normalized = value.replace('\r', ' ').replace('\n', ' ').trim();
        return normalized.isEmpty() ? fallback : normalized;
    }

    static final class ConnectionDiagnosticsHandler extends ChannelInboundHandlerAdapter {
        @Override
        public void channelActive(ChannelHandlerContext context) throws Exception {
            LOGGER.atInfo().log(
                    "Bedrock NetherNet peer channel active from " + context.channel().remoteAddress()
            );
            super.channelActive(context);
        }

        @Override
        public void channelInactive(ChannelHandlerContext context) throws Exception {
            LOGGER.atInfo().log(
                    "Bedrock NetherNet peer channel closed from " + context.channel().remoteAddress()
            );
            super.channelInactive(context);
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext context, Throwable cause) {
            LOGGER.atSevere().log(
                    "Bedrock network pipeline failed from " + context.channel().remoteAddress()
                            + " before or during session setup: " + describeCause(cause)
                            + "\n" + stackTrace(cause)
            );
            context.close();
        }

        private static String describeCause(Throwable cause) {
            StringBuilder description = new StringBuilder();
            Throwable current = cause;
            for (int depth = 0; current != null && depth < 8; depth++, current = current.getCause()) {
                if (description.length() > 0) {
                    description.append(" caused by ");
                }
                description.append(current.getClass().getSimpleName());
                if (current.getMessage() != null && !current.getMessage().isBlank()) {
                    description.append(": ").append(current.getMessage());
                }
            }
            return description.toString();
        }

        private static String stackTrace(Throwable cause) {
            StringWriter writer = new StringWriter();
            cause.printStackTrace(new PrintWriter(writer));
            return writer.toString();
        }
    }

    private static BedrockCodec loadBedrockCodec() {
        Thread thread = Thread.currentThread();
        ClassLoader previousContextClassLoader = thread.getContextClassLoader();
        try {
            thread.setContextClassLoader(BedrockGateway.class.getClassLoader());
            return Bedrock_v2259.CODEC;
        } finally {
            thread.setContextClassLoader(previousContextClassLoader);
        }
    }

    public void shutdown() {
        if (serverChannel != null) {
            LOGGER.atInfo().log("Stopping Bedrock NetherNet listener");
            serverChannel.close().syncUninterruptibly();
            serverChannel = null;
        }
        if (signaling != null) {
            signaling.close();
            signaling = null;
        }
        if (eventLoopGroup != null) {
            eventLoopGroup.shutdownGracefully(0, 2, TimeUnit.SECONDS).syncUninterruptibly();
            eventLoopGroup = null;
        }
        bedrockInitializer = null;
        blockRegistry = null;
    }
}
