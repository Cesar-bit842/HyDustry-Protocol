package Hytale.Modification.hydustryprotocol.network.hytale;

import com.hypixel.hytale.logger.HytaleLogger;
import com.hypixel.hytale.protocol.CachedPacket;
import com.hypixel.hytale.protocol.Packet;
import com.hypixel.hytale.protocol.ToClientPacket;
import com.hypixel.hytale.protocol.ToServerPacket;
import com.hypixel.hytale.protocol.packets.interface_.AddToServerPlayerList;
import com.hypixel.hytale.protocol.packets.interface_.RemoveFromServerPlayerList;
import com.hypixel.hytale.protocol.packets.interface_.ServerInfo;
import com.hypixel.hytale.protocol.packets.interface_.ServerMessage;
import com.hypixel.hytale.protocol.packets.player.ClientReady;
import com.hypixel.hytale.protocol.packets.player.JoinWorld;
import com.hypixel.hytale.protocol.packets.setup.RequestAssets;
import com.hypixel.hytale.protocol.packets.setup.SetupFinalize;
import com.hypixel.hytale.protocol.packets.setup.ViewRadius;
import com.hypixel.hytale.protocol.packets.setup.WorldLoadFinished;
import com.hypixel.hytale.protocol.packets.setup.WorldSettings;
import com.hypixel.hytale.server.core.HytaleServer;
import com.hypixel.hytale.server.core.auth.PlayerAuthentication;
import com.hypixel.hytale.server.core.io.PacketHandler;
import com.hypixel.hytale.server.core.io.ProtocolVersion;
import com.hypixel.hytale.server.core.io.handlers.SetupPacketHandler;
import com.hypixel.hytale.server.core.io.netty.NettyUtil;
import com.hypixel.hytale.server.core.io.netty.PlayerChannelHandler;
import io.netty.channel.AbstractChannel;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelConfig;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelMetadata;
import io.netty.channel.ChannelOutboundBuffer;
import io.netty.channel.ChannelPromise;
import org.cloudburstmc.protocol.bedrock.BedrockServerSession;

import java.lang.foreign.MemorySegment;
import java.lang.reflect.Method;
import java.net.SocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public final class HytaleClientChannel extends AbstractChannel {
    private static final HytaleLogger LOGGER = HytaleLogger.forEnclosingClass();
    private static final int HYTALE_PROTOCOL_CRC = -1356075132;

    private final BedrockServerSession bedrockSession;
    private final Consumer<Packet> outboundPacketHandler;
    private final Queue<PendingOutboundPacket> pendingOutboundPackets = new ConcurrentLinkedQueue<>();
    private volatile boolean closed;

    private HytaleClientChannel(
            BedrockServerSession bedrockSession,
            Consumer<Packet> outboundPacketHandler
    ) {
        super(null);
        this.bedrockSession = bedrockSession;
        this.outboundPacketHandler = outboundPacketHandler;
    }

    public static HytaleClientChannel create(
            BedrockServerSession bedrockSession,
            Consumer<Packet> outboundPacketHandler
    ) throws InterruptedException {
        HytaleClientChannel channel = new HytaleClientChannel(bedrockSession, outboundPacketHandler);
        bedrockSession.getPeer().getChannel().eventLoop().register(channel).sync();

        return channel;
    }

    public void startSetup(UUID uuid, String username) throws Exception {
        SetupPacketHandler setupHandler = new SetupPacketHandler(
                new NettyUtil.NettyChannelConnection(this),
                new ProtocolVersion(HYTALE_PROTOCOL_CRC),
                "en-US",
                new PlayerAuthentication(uuid, username)
        );
        pipeline().addLast(NettyUtil.HANDLER, new PlayerChannelHandler(setupHandler));

        HytaleServer server = HytaleServer.get();
        Duration initialTimeout = server.getConfig().getConnectionTimeouts().getInitial();
        Method initStage = PacketHandler.class.getDeclaredMethod(
                "initStage",
                String.class,
                Duration.class,
                BooleanSupplier.class
        );
        initStage.setAccessible(true);
        initStage.invoke(setupHandler, "initial", initialTimeout, (BooleanSupplier) () -> true);
        setupHandler.registered(null);
    }

    public void send(ToServerPacket packet) {
        ChannelHandler channelHandler = pipeline().get(NettyUtil.HANDLER);
        if (!(channelHandler instanceof PlayerChannelHandler playerChannelHandler)) {
            LOGGER.atSevere().log(
                    "Cannot send Hytale packet " + packet.getClass().getSimpleName()
                            + " for Bedrock session " + bedrockSession.getSocketAddress()
                            + ": player channel handler is missing"
            );
            return;
        }

        PacketHandler handler = playerChannelHandler.getHandler();
        if (handler == null) {
            LOGGER.atSevere().log(
                    "Cannot send Hytale packet " + packet.getClass().getSimpleName()
                            + " for Bedrock session " + bedrockSession.getSocketAddress()
                            + ": active packet handler is missing"
            );
            return;
        }

        if (packet instanceof RequestAssets
                || packet instanceof ViewRadius
                || packet instanceof SetupFinalize
                || packet instanceof ClientReady
                || packet instanceof com.hypixel.hytale.protocol.packets.interface_.ChatMessage) {
            LOGGER.atInfo().log(
                    "Sending Hytale packet " + packet.getClass().getSimpleName()
                            + " for Bedrock session " + bedrockSession.getSocketAddress()
            );
        }
        handler.handle(packet);
    }

    /**
     * Snapshot outbound Hytale packets synchronously, in the caller's thread.
     *
     * CachedPacket is owned by the sender: broadcast code may close it as soon
     * as write(...) returns for every recipient. Queueing the CachedPacket
     * itself in Netty's outbound buffer therefore races with that close and
     * produces "CachedPacket buffer was released before serialization
     * completed" when the fake channel eventually flushes. Decoding here,
     * before returning to the sender, copies the packet while it is still
     * valid. The decoded packet is then delivered on the Bedrock event loop
     * when the channel is flushed, preserving the previous threading model.
     */
    @Override
    public ChannelFuture write(Object message) {
        return write(message, newPromise());
    }

    @Override
    public ChannelFuture write(Object message, ChannelPromise promise) {
        if (!(message instanceof Packet) && !(message instanceof Packet[])) {
            return super.write(message, promise);
        }

        try {
            List<Packet> packets = snapshotPackets(message);
            for (int i = 0; i < packets.size(); i++) {
                ChannelPromise packetPromise = i == packets.size() - 1 ? promise : null;
                pendingOutboundPackets.add(new PendingOutboundPacket(packets.get(i), packetPromise));
            }
            if (packets.isEmpty()) {
                promise.trySuccess();
            }
        } catch (RuntimeException e) {
            LOGGER.atSevere().log(
                    "Failed to snapshot Hytale packet " + packetTypeName(message)
                            + " for Bedrock session " + bedrockSession.getSocketAddress() + ": "
                            + e.getClass().getSimpleName() + ": " + e.getMessage()
            );
            promise.tryFailure(e);
        }
        return promise;
    }

    @Override
    public ChannelFuture writeAndFlush(Object message) {
        return writeAndFlush(message, newPromise());
    }

    @Override
    public ChannelFuture writeAndFlush(Object message, ChannelPromise promise) {
        ChannelFuture future = write(message, promise);
        flush();
        return future;
    }

    @Override
    public Channel flush() {
        List<PendingOutboundPacket> packetsToDeliver = new ArrayList<>();
        PendingOutboundPacket pending;
        while ((pending = pendingOutboundPackets.poll()) != null) {
            packetsToDeliver.add(pending);
        }

        if (!packetsToDeliver.isEmpty()) {
            if (eventLoop() == null || eventLoop().isShutdown()) {
                pendingOutboundPackets.addAll(packetsToDeliver);
            } else {
                eventLoop().execute(() -> {
                    for (PendingOutboundPacket packetToDeliver : packetsToDeliver) {
                        deliverOutboundPacket(packetToDeliver);
                    }
                });
            }
        }

        // Flush anything that entered Netty's outbound buffer through the
        // pipeline instead of Channel.write(...).
        return super.flush();
    }

    private List<Packet> snapshotPackets(Object message) {
        List<Packet> packets = new ArrayList<>();
        if (message instanceof Packet packet) {
            packets.add(snapshotPacket(packet));
        } else if (message instanceof Packet[] packetArray) {
            for (Packet packet : packetArray) {
                if (packet != null) {
                    packets.add(snapshotPacket(packet));
                }
            }
        }
        return packets;
    }

    private Packet snapshotPacket(Packet packet) {
        if (packet instanceof CachedPacket<?> cachedPacket) {
            // Do not close it: the sender owns the CachedPacket and may still
            // need it for other recipients.
            return decodeCachedPacket(cachedPacket);
        }
        if (packet instanceof ToClientPacket toClientPacket) {
            // writeNoCache(...) packets are mutable, so copy them through a
            // cache that this channel owns before queueing the decoded form.
            try (CachedPacket<?> cachedPacket = CachedPacket.cache(toClientPacket)) {
                return decodeCachedPacket(cachedPacket);
            }
        }
        return packet;
    }

    private void deliverOutboundPacket(PendingOutboundPacket pending) {
        try {
            logHandshakePacket(pending.packet());
            outboundPacketHandler.accept(pending.packet());
            if (pending.promise() != null) {
                pending.promise().trySuccess();
            }
        } catch (RuntimeException e) {
            LOGGER.atSevere().log(
                    "Failed to process Hytale packet " + pending.packet().getClass().getSimpleName()
                            + " for Bedrock session " + bedrockSession.getSocketAddress() + ": "
                            + e.getClass().getSimpleName() + ": " + e.getMessage()
            );
            if (pending.promise() != null) {
                pending.promise().tryFailure(e);
            }
        }
    }

    private static String packetTypeName(Object message) {
        if (message instanceof CachedPacket<?> cachedPacket) {
            return cachedPacket.getPacketType().getSimpleName();
        }
        if (message instanceof Packet packet) {
            return packet.getClass().getSimpleName();
        }
        if (message instanceof Packet[]) {
            return "Packet[]";
        }
        return message == null ? "null" : message.getClass().getSimpleName();
    }

    private record PendingOutboundPacket(Packet packet, ChannelPromise promise) {
    }

    @Override
    public ChannelConfig config() {
        return bedrockSession.getPeer().getChannel().config();
    }

    @Override
    public boolean isOpen() {
        return !closed;
    }

    @Override
    public boolean isActive() {
        return !closed;
    }

    @Override
    public ChannelMetadata metadata() {
        return bedrockSession.getPeer().getChannel().metadata();
    }

    @Override
    protected AbstractUnsafe newUnsafe() {
        return new FakeUnsafe();
    }

    @Override
    protected boolean isCompatible(io.netty.channel.EventLoop loop) {
        return true;
    }

    @Override
    protected SocketAddress localAddress0() {
        return bedrockSession.getPeer().getChannel().localAddress();
    }

    @Override
    protected SocketAddress remoteAddress0() {
        return bedrockSession.getSocketAddress();
    }

    @Override
    protected void doBind(SocketAddress localAddress) {
    }

    @Override
    protected void doDisconnect() {
        doClose();
    }

    @Override
    protected void doClose() {
        closed = true;
        PendingOutboundPacket pending;
        while ((pending = pendingOutboundPackets.poll()) != null) {
            if (pending.promise() != null) {
                pending.promise().tryFailure(new IllegalStateException("Hytale client channel closed"));
            }
        }
    }

    @Override
    protected void doBeginRead() {
    }

    @Override
    protected void doWrite(ChannelOutboundBuffer outboundBuffer) {
        for (;;) {
            Object message = outboundBuffer.current();
            if (message == null) {
                return;
            }
            try {
                if (message instanceof Packet packet) {
                    handleOutboundPacket(packet);
                } else if (message instanceof Packet[] packets) {
                    for (Packet packet : packets) {
                        handleOutboundPacket(packet);
                    }
                } else {
                    throw new IllegalArgumentException(
                            "Unexpected Hytale channel message type: " + message.getClass().getName()
                    );
                }
                outboundBuffer.remove();
            } catch (RuntimeException e) {
                LOGGER.atSevere().log(
                        "Failed to process Hytale packet for Bedrock session "
                                + bedrockSession.getSocketAddress() + ": "
                                + e.getClass().getSimpleName() + ": " + e.getMessage()
                );
                outboundBuffer.remove(e);
            }
        }
    }

    private void handleOutboundPacket(Packet packet) {
        // Fallback for packets that reach the outbound buffer through the
        // pipeline. Channel.write(...) normally snapshots them earlier.
        deliverOutboundPacket(new PendingOutboundPacket(snapshotPacket(packet), null));
    }

    private Packet decodeCachedPacket(CachedPacket<?> cachedPacket) {
        try {
            byte[] data = new byte[cachedPacket.getCachedSize()];
            cachedPacket.serialize(MemorySegment.ofArray(data), 0);
            Method decoder = cachedPacket.getPacketType().getMethod("toObject", MemorySegment.class, int.class);
            Object decoded = decoder.invoke(null, MemorySegment.ofArray(data), 0);
            if (decoded instanceof Packet packet) {
                return packet;
            }
            throw new IllegalStateException(
                    "Decoded Hytale packet is not a Packet: " + cachedPacket.getPacketType().getName()
            );
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(
                    "Failed to decode cached Hytale packet " + cachedPacket.getPacketType().getName(),
                    e
            );
        }
    }

    private void logHandshakePacket(Packet packet) {
        if (packet instanceof WorldSettings
                || packet instanceof ServerInfo
                || packet instanceof WorldLoadFinished
                || packet instanceof JoinWorld
                || packet instanceof AddToServerPlayerList
                || packet instanceof RemoveFromServerPlayerList
                || packet instanceof ServerMessage) {
            LOGGER.atInfo().log(
                    "Received Hytale packet " + packet.getClass().getSimpleName()
                            + " for Bedrock session " + bedrockSession.getSocketAddress()
            );
        }
    }

    private final class FakeUnsafe extends AbstractUnsafe {
        @Override
        public void connect(SocketAddress remoteAddress, SocketAddress localAddress, ChannelPromise promise) {
            promise.setSuccess();
        }
    }
}
