package Hytale.Modification.hydustryprotocol.network.bedrock;

import Hytale.Modification.hydustryprotocol.config.HyDustryConfig;
import io.netty.channel.Channel;
import org.cloudburstmc.protocol.bedrock.BedrockPeer;
import org.cloudburstmc.protocol.bedrock.BedrockServerSession;
import org.cloudburstmc.protocol.bedrock.PacketDirection;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.CompressionCodec;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.NoopCompression;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.SimpleCompressionStrategy;
import org.cloudburstmc.protocol.bedrock.netty.codec.packet.BedrockPacketCodec;
import org.cloudburstmc.protocol.bedrock.netty.codec.packet.BedrockPacketCodec_v3;
import org.cloudburstmc.protocol.bedrock.netty.initializer.BedrockServerInitializer;

import java.util.Set;

// NetherNet's Bedrock pipeline follows GeyserMC's MIT-licensed transport adapter.
final class NetherNetBedrockInitializer extends BedrockServerInitializer {
    private static final SimpleCompressionStrategy NOOP_STRATEGY =
            new SimpleCompressionStrategy(new NoopCompression());

    private final HyDustryConfig config;
    private final BedrockResourcePacks resourcePacks;
    private final BedrockBlockRegistry blockRegistry;
    private final BedrockCodec codec;
    private final Set<BedrockConnection> onlineConnections;

    NetherNetBedrockInitializer(
            HyDustryConfig config,
            BedrockResourcePacks resourcePacks,
            BedrockBlockRegistry blockRegistry,
            BedrockCodec codec,
            Set<BedrockConnection> onlineConnections
    ) {
        this.config = config;
        this.resourcePacks = resourcePacks;
        this.blockRegistry = blockRegistry;
        this.codec = codec;
        this.onlineConnections = onlineConnections;
    }

    @Override
    protected void preInitChannel(Channel channel) {
        channel.attr(PacketDirection.ATTRIBUTE).set(PacketDirection.CLIENT_BOUND);
        channel.pipeline()
                .addLast(NetherNetFrameCodec.NAME, NetherNetFrameCodec.INSTANCE)
                .addLast(CompressionCodec.NAME, new CompressionCodec(NOOP_STRATEGY, false));
    }

    @Override
    protected void initPacketCodec(Channel channel) {
        channel.pipeline().addLast(BedrockPacketCodec.NAME, new BedrockPacketCodec_v3());
    }

    @Override
    protected void postInitChannel(Channel channel) throws Exception {
        super.postInitChannel(channel);
        channel.pipeline().addAfter(
                BedrockPeer.NAME,
                BedrockGateway.CONNECTION_DIAGNOSTICS_HANDLER,
                new BedrockGateway.ConnectionDiagnosticsHandler()
        );
    }

    @Override
    public void initSession(BedrockServerSession session) {
        session.setCodec(codec);
        session.setPacketHandler(new BedrockConnection(
                config,
                resourcePacks,
                blockRegistry,
                session,
                onlineConnections
        ));
    }

    @Override
    protected BedrockPeer createPeer(Channel channel) {
        return new NetherNetBedrockPeer(channel, this::createSession);
    }
}
