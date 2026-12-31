package Hytale.Modification.hydustryprotocol.network.bedrock;

import Hytale.Modification.hydustryprotocol.config.HyDustryConfig;
import Hytale.Modification.hydustryprotocol.network.hytale.HytaleClientChannel;
import com.hypixel.hytale.logger.HytaleLogger;
import com.hypixel.hytale.server.core.util.MessageUtil;
import com.hypixel.hytale.protocol.Direction;
import com.hypixel.hytale.protocol.FormattedMessage;
import com.hypixel.hytale.protocol.MovementStates;
import com.hypixel.hytale.protocol.Position;
import com.hypixel.hytale.protocol.TeleportAck;
import com.hypixel.hytale.protocol.packets.interface_.AddToServerPlayerList;
import com.hypixel.hytale.protocol.packets.interface_.ChatMessage;
import com.hypixel.hytale.protocol.packets.interface_.RemoveFromServerPlayerList;
import com.hypixel.hytale.protocol.packets.interface_.ServerMessage;
import com.hypixel.hytale.protocol.packets.interface_.ServerPlayerListPlayer;
import com.hypixel.hytale.protocol.packets.player.ClientMovement;
import com.hypixel.hytale.protocol.packets.player.ClientTeleport;
import com.hypixel.hytale.protocol.packets.setup.WorldLoadFinished;
import com.hypixel.hytale.protocol.ComponentUpdate;
import com.hypixel.hytale.protocol.ModelTransform;
import com.hypixel.hytale.protocol.NameplateUpdate;
import com.hypixel.hytale.protocol.PlayerSkinUpdate;
import com.hypixel.hytale.protocol.TransformUpdate;
import com.hypixel.hytale.protocol.packets.entities.EntityUpdates;
import com.hypixel.hytale.protocol.packets.world.ServerSetBlock;
import com.hypixel.hytale.protocol.packets.world.ServerSetBlocks;
import com.hypixel.hytale.protocol.packets.world.SetBlockCmd;
import com.hypixel.hytale.protocol.packets.world.SetChunk;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import io.netty.buffer.Unpooled;
import org.cloudburstmc.math.vector.Vector2f;
import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.math.vector.Vector3i;
import org.cloudburstmc.nbt.NbtList;
import org.cloudburstmc.nbt.NbtMap;
import org.cloudburstmc.nbt.NbtType;
import org.cloudburstmc.protocol.bedrock.BedrockServerSession;
import org.cloudburstmc.protocol.bedrock.codec.v2259.Bedrock_v2259;
import org.cloudburstmc.protocol.bedrock.data.AttributeData;
import org.cloudburstmc.protocol.bedrock.data.BuildPlatform;
import org.cloudburstmc.protocol.bedrock.data.camera.CameraPreset;
import org.cloudburstmc.protocol.bedrock.data.ExperimentData;
import org.cloudburstmc.protocol.bedrock.data.GamePublishSetting;
import org.cloudburstmc.protocol.bedrock.data.GameType;
import org.cloudburstmc.protocol.bedrock.data.PacketCompressionAlgorithm;
import org.cloudburstmc.protocol.bedrock.data.PlayerAuthInputData;
import org.cloudburstmc.protocol.bedrock.data.PlayerPermission;
import org.cloudburstmc.protocol.bedrock.data.SpawnBiomeType;
import org.cloudburstmc.protocol.bedrock.data.auth.AuthType;
import org.cloudburstmc.protocol.bedrock.data.biome.BiomeDefinitionData;
import org.cloudburstmc.protocol.bedrock.data.biome.BiomeDefinitions;
import org.cloudburstmc.protocol.bedrock.data.PlayerActionType;
import org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData;
import org.cloudburstmc.protocol.bedrock.data.skin.ImageData;
import org.cloudburstmc.protocol.bedrock.data.skin.SerializedSkin;
import org.cloudburstmc.protocol.bedrock.packet.AvailableEntityIdentifiersPacket;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacketHandler;
import org.cloudburstmc.protocol.bedrock.packet.BiomeDefinitionListPacket;
import org.cloudburstmc.protocol.bedrock.packet.CameraPresetsPacket;
import org.cloudburstmc.protocol.bedrock.packet.ChunkRadiusUpdatedPacket;
import org.cloudburstmc.protocol.bedrock.packet.ClientToServerHandshakePacket;
import org.cloudburstmc.protocol.bedrock.packet.CreativeContentPacket;
import org.cloudburstmc.protocol.bedrock.packet.ItemComponentPacket;
import org.cloudburstmc.protocol.bedrock.packet.JigsawStructureDataPacket;
import org.cloudburstmc.protocol.bedrock.packet.LevelChunkPacket;
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket;
import org.cloudburstmc.protocol.bedrock.packet.NetworkChunkPublisherUpdatePacket;
import org.cloudburstmc.protocol.bedrock.packet.NetworkSettingsPacket;
import org.cloudburstmc.protocol.bedrock.packet.PlayStatusPacket;
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket;
import org.cloudburstmc.protocol.bedrock.packet.PlayerListPacket;
import org.cloudburstmc.protocol.bedrock.packet.RequestChunkRadiusPacket;
import org.cloudburstmc.protocol.bedrock.packet.RequestNetworkSettingsPacket;
import org.cloudburstmc.protocol.bedrock.packet.ResourcePackClientResponsePacket;
import org.cloudburstmc.protocol.bedrock.packet.ResourcePackChunkRequestPacket;
import org.cloudburstmc.protocol.bedrock.packet.ServerToClientHandshakePacket;
import org.cloudburstmc.protocol.bedrock.packet.SetCommandsEnabledPacket;
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket;
import org.cloudburstmc.protocol.bedrock.packet.UpdateAttributesPacket;
import org.cloudburstmc.protocol.bedrock.packet.InventoryTransactionPacket;
import org.cloudburstmc.protocol.bedrock.packet.PlayerActionPacket;
import org.cloudburstmc.protocol.bedrock.packet.TextPacket;
import org.cloudburstmc.protocol.bedrock.packet.AddPlayerPacket;
import org.cloudburstmc.protocol.bedrock.packet.MoveEntityAbsolutePacket;
import org.cloudburstmc.protocol.bedrock.packet.MovePlayerPacket;
import org.cloudburstmc.protocol.bedrock.packet.RemoveEntityPacket;
import org.cloudburstmc.protocol.bedrock.packet.UpdateBlockPacket;
import org.cloudburstmc.protocol.bedrock.packet.VoxelShapesPacket;
import org.cloudburstmc.protocol.bedrock.data.SerializableVoxelShape;
import org.cloudburstmc.protocol.bedrock.util.ChainValidationResult;
import org.cloudburstmc.protocol.bedrock.util.EncryptionUtils;
import org.cloudburstmc.protocol.common.PacketSignal;
import org.cloudburstmc.protocol.common.util.OptionalBoolean;

import java.awt.Color;
import java.io.IOException;
import java.security.KeyPair;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class BedrockConnection implements BedrockPacketHandler {
    private static final HytaleLogger LOGGER = HytaleLogger.forEnclosingClass();
    private static final BiomeDefinitions AIR_WORLD_BIOMES = new BiomeDefinitions(Map.of(
            "minecraft:plains",
            new BiomeDefinitionData(
                    null, 0.8f, 0.4f, 0f, 0f, 0f, 0f,
                    0.125f, 0.05f, new Color(68, 175, 245, 165), true, null, null
            )
    ));
    private static final NbtMap PLAYER_ENTITY_IDENTIFIER = NbtMap.builder()
            .putString("bid", "minecraft:")
            .putBoolean("hasspawnegg", false)
            .putString("id", "minecraft:player")
            .putInt("rid", 257)
            .putBoolean("summonable", false)
            .build();
    private final HyDustryConfig config;
    private final BedrockResourcePacks resourcePacks;
    private final BedrockBlockRegistry blockRegistry;
    private final BedrockServerSession session;
    private final Set<BedrockConnection> onlineConnections;
    private final Set<Long> activeChunkPositions = ConcurrentHashMap.newKeySet();
    // Bedrock has no per-chunk acknowledgement. Chunks are therefore
    // coalesced, paced, and resent as verification passes (see pumpChunks).
    private final Map<Long, Long> dirtyChunks = new ConcurrentHashMap<>();
    private final Map<Long, Long> verifyChunks = new ConcurrentHashMap<>();
    private final Map<Long, Integer> verificationPasses = new ConcurrentHashMap<>();
    private final Map<ChunkSectionPos, int[]> blockSections = new HashMap<>();
    private final Map<ChunkSectionPos, int[]> blockRotations = new HashMap<>();
    private final Queue<Runnable> pendingBlockUpdates = new ArrayDeque<>();
    private final Map<ChunkSectionPos, Set<Vector3i>> renderedBlocks = new HashMap<>();
    private final Map<Integer, RemotePlayerState> remotePlayers = new HashMap<>();
    private final Map<String, UUID> hytalePlayerUuids = new HashMap<>();

    private Stage stage = Stage.NETWORK_SETTINGS;
    private UUID uuid;
    private String bedrockUsername;
    private HytaleClientChannel hytaleChannel;
    private int chunkRadius;
    private int lastChunkX = Integer.MIN_VALUE;
    private int lastChunkZ = Integer.MIN_VALUE;
    private Vector3i playerPosition = Vector3i.from(0, 64, 0);
    private boolean resourcePackStackSent;
    private boolean hytaleSetupFinalized;
    private boolean hytaleWorldJoined;
    private boolean hytaleReady;
    private static final double BEDROCK_EYE_HEIGHT = 1.62;
    private boolean ownPositionSynced;
    private long missingDefinitionCells;
    private long fallbackRotationCells;
    private long lastChunkDiagnosticLog;
    private Byte pendingTeleportAckId;
    private Position pendingTeleportPosition;

    //Connection
    public BedrockConnection(
            HyDustryConfig config,
            BedrockResourcePacks resourcePacks,
            BedrockBlockRegistry blockRegistry,
            BedrockServerSession session,
            Set<BedrockConnection> onlineConnections
    ) {
        this.config = config;
        this.resourcePacks = resourcePacks;
        this.blockRegistry = blockRegistry;
        this.session = session;
        this.onlineConnections = onlineConnections;
        LOGGER.atInfo().log("Registered Bedrock packet handler for " + session.getSocketAddress());
    }

    @Override /* Packages */
    public PacketSignal handlePacket(BedrockPacket packet) {
        if (!(packet instanceof PlayerAuthInputPacket)) {
            LOGGER.atInfo().log(
                    "Received Bedrock packet " + packet.getClass().getSimpleName()
                            + " from " + session.getSocketAddress() + " during " + stage
            );
        }
        if (packet instanceof RequestNetworkSettingsPacket request) {
            return handleNetworkSettings(request);
        }
        if (packet instanceof LoginPacket login) {
            return handleLogin(login);
        }
        if (packet instanceof ClientToServerHandshakePacket) {
            return handleHandshake();
        }
        if (packet instanceof ResourcePackClientResponsePacket response) {
            return handleResourcePackResponse(response);
        }
        if (packet instanceof ResourcePackChunkRequestPacket request) {
            return handleResourcePackChunk(request);
        }
        if (packet instanceof PlayerAuthInputPacket input) {
            return handleMovement(input);
        }
        if (packet instanceof RequestChunkRadiusPacket request) {
            return handleChunkRadius(request);
        }
        if (packet instanceof TextPacket text) {
            return handleChat(text);
        }
        if (packet instanceof PlayerActionPacket action) {
            return handlePlayerAction(action);
        }
        if (packet instanceof InventoryTransactionPacket transaction) {
            return handleInventoryTransaction(transaction);
        }

        return PacketSignal.HANDLED;
    }

    // Block inspector: tapping/holding a block in Bedrock reports what
    // Hytale has there and exactly what identity we sent for it.
    private PacketSignal handlePlayerAction(PlayerActionPacket packet) {
        if (stage != Stage.PLAY
                || (packet.getAction() != PlayerActionType.START_BREAK
                && packet.getAction() != PlayerActionType.GET_UPDATED_BLOCK)) {
            return PacketSignal.HANDLED;
        }
        int worldX = packet.getBlockPosition().getX();
        int worldY = packet.getBlockPosition().getY();
        int worldZ = packet.getBlockPosition().getZ();
        ChunkSectionPos section = new ChunkSectionPos(
                Math.floorDiv(worldX, 32), Math.floorDiv(worldY, 32), Math.floorDiv(worldZ, 32));
        int[] blocks = blockSections.get(section);
        if (blocks == null) {
            return PacketSignal.HANDLED;
        }
        int index = Math.floorMod(worldY, 32) * 1024
                + Math.floorMod(worldZ, 32) * 32
                + Math.floorMod(worldX, 32);
        int[] rotations = blockRotations.get(section);
        int rotation = rotations == null ? 0 : rotations[index];
        String report = "[Inspector] (" + worldX + ", " + worldY + ", " + worldZ + ") "
                + blockRegistry.describe(blocks[index], rotation)
                + " neighbors=" + neighborRotations(worldX, worldY, worldZ);
        LOGGER.atInfo().log(report);
        sendSystemMessage(report);
        return PacketSignal.HANDLED;
    }

    private PacketSignal handleInventoryTransaction(InventoryTransactionPacket packet) {
        if (stage != Stage.PLAY || packet.getBlockPosition() == null) {
            return PacketSignal.HANDLED;
        }
        inspectBlock(packet.getBlockPosition().getX(),
                packet.getBlockPosition().getY(),
                packet.getBlockPosition().getZ());
        return PacketSignal.HANDLED;
    }

    private void inspectBlock(int worldX, int worldY, int worldZ) {
        ChunkSectionPos section = new ChunkSectionPos(
                Math.floorDiv(worldX, 32), Math.floorDiv(worldY, 32), Math.floorDiv(worldZ, 32));
        int[] blocks = blockSections.get(section);
        if (blocks == null) {
            return;
        }
        int index = Math.floorMod(worldY, 32) * 1024
                + Math.floorMod(worldZ, 32) * 32
                + Math.floorMod(worldX, 32);
        int[] rotations = blockRotations.get(section);
        int rotation = rotations == null ? 0 : rotations[index];
        String report = "[Inspector] (" + worldX + ", " + worldY + ", " + worldZ + ") "
                + blockRegistry.describe(blocks[index], rotation)
                + " neighbors=" + neighborRotations(worldX, worldY, worldZ);
        LOGGER.atInfo().log(report);
        sendSystemMessage(report);
    }


    /** Rotations of the 6 neighbouring cells, to spot an index offset. */
    private String neighborRotations(int x, int y, int z) {
        int[][] offsets = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        String[] names = {"+x", "-x", "+y", "-y", "+z", "-z"};
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < offsets.length; i++) {
            int nx = x + offsets[i][0];
            int ny = y + offsets[i][1];
            int nz = z + offsets[i][2];
            ChunkSectionPos section = new ChunkSectionPos(
                    Math.floorDiv(nx, 32), Math.floorDiv(ny, 32), Math.floorDiv(nz, 32));
            int[] rotations = blockRotations.get(section);
            int index = Math.floorMod(ny, 32) * 1024
                    + Math.floorMod(nz, 32) * 32 + Math.floorMod(nx, 32);
            out.append(names[i]).append("=")
                    .append(rotations == null ? "?" : rotations[index]).append(" ");
        }
        return out.toString().trim();
    }

    private void sendSystemMessage(String text) {
        TextPacket packet = new TextPacket();
        packet.setType(TextPacket.Type.SYSTEM);
        packet.setNeedsTranslation(false);
        packet.setSourceName("");
        packet.setMessage(text);
        packet.setParameters(List.of());
        packet.setXuid("");
        packet.setPlatformChatId("");
        packet.setFilteredMessage("");
        packet.setQueue(false);
        session.sendPacket(packet);
    }

    //Radius Chunks draw
    private PacketSignal handleChunkRadius(RequestChunkRadiusPacket packet) {
        if (stage != Stage.PLAY) {
            return PacketSignal.HANDLED;
        }
        chunkRadius = Math.max(2, Math.min(packet.getRadius(), 4));
        ChunkRadiusUpdatedPacket response = new ChunkRadiusUpdatedPacket();
        response.setRadius(chunkRadius);
        session.sendPacket(response);
        activeChunkPositions.clear();
        dirtyChunks.clear();
        verifyChunks.clear();
        verificationPasses.clear();
        lastChunkX = Integer.MIN_VALUE;
        lastChunkZ = Integer.MIN_VALUE;
        updateEmptyChunks(playerPosition);
        return PacketSignal.HANDLED;
    }

    //Update Chunks -> VoidChunks
    private void updateEmptyChunks(Vector3i position) {
        int centerX = position.getX() >> 4;
        int centerZ = position.getZ() >> 4;
        if (centerX == lastChunkX && centerZ == lastChunkZ) {
            return;
        }
        lastChunkX = centerX;
        lastChunkZ = centerZ;

        Set<Long> nextChunkPositions = new HashSet<>();
        Set<Long> newlyPublished = new HashSet<>();
        for (int x = centerX - chunkRadius; x <= centerX + chunkRadius; x++) {
            for (int z = centerZ - chunkRadius; z <= centerZ + chunkRadius; z++) {
                long key = chunkKey(x, z);
                nextChunkPositions.add(key);
                if (!activeChunkPositions.contains(key)) {
                    newlyPublished.add(key);
                }
            }
        }

        NetworkChunkPublisherUpdatePacket publisherUpdate = new NetworkChunkPublisherUpdatePacket();
        publisherUpdate.setPosition(position);
        publisherUpdate.setRadius(chunkRadius << 4);
        session.sendPacket(publisherUpdate);

        activeChunkPositions.clear();
        activeChunkPositions.addAll(nextChunkPositions);
        dirtyChunks.keySet().retainAll(nextChunkPositions);
        verifyChunks.keySet().retainAll(nextChunkPositions);
        verificationPasses.keySet().retainAll(nextChunkPositions);
        for (long key : newlyPublished) {
            markChunkDirty(key, 0);
        }

        if (ownPositionSynced) {
            blockSections.entrySet().removeIf(entry -> {
                ChunkSectionPos section = entry.getKey();
                int sectionCenterX = section.x() * 32 + 16;
                int sectionCenterZ = section.z() * 32 + 16;
                boolean farAway = Math.abs(sectionCenterX - position.getX()) > 160
                        || Math.abs(sectionCenterZ - position.getZ()) > 160;
                if (farAway) {
                    renderedBlocks.remove(section);
                    blockRotations.remove(section);
                }
                return farAway;
            });
        }
    }

    private void markChunkDirty(long key, long delayMillis) {
        // A newer section supersedes any pending verification resend.
        verifyChunks.remove(key);
        verificationPasses.remove(key);
        dirtyChunks.put(key, System.currentTimeMillis() + delayMillis);
    }

    /**
     * Sends queued chunks nearest-first, at most two per movement packet.
     * Bedrock never acknowledges a LevelChunkPacket, so each chunk also gets
     * two delayed verification resends; if the client dropped or overwrote
     * the first copy with an older incomplete one, a later pass repairs it
     * without touching chunks that already loaded. Repeated SetChunk
     * sections for the same column coalesce into one send after a short
     * quiet period instead of flooding the client with partial copies.
     */
    private void pumpChunks() {
        long now = System.currentTimeMillis();
        if (now - lastChunkDiagnosticLog > 10000
                && (missingDefinitionCells > 0 || fallbackRotationCells > 0)) {
            lastChunkDiagnosticLog = now;
            LOGGER.atWarning().log("Chunk diagnostics for " + session.getSocketAddress()
                    + ": " + missingDefinitionCells + " cell(s) sent as air (no definition), "
                    + fallbackRotationCells + " cell(s) sent unrotated (rotation not covered)");
        }
        int budget = 2;
        while (budget > 0) {
            Long next = nearestDueChunk(dirtyChunks, now);
            boolean verification = false;
            if (next == null) {
                next = nearestDueChunk(verifyChunks, now);
                verification = next != null;
            }
            if (next == null) {
                return;
            }
            if (!activeChunkPositions.contains(next)) {
                dirtyChunks.remove(next);
                verifyChunks.remove(next);
                verificationPasses.remove(next);
                continue;
            }
            if (verification) {
                verifyChunks.remove(next);
                int pass = verificationPasses.getOrDefault(next, 0);
                sendLevelChunk((int) (next >> 32), (int) (long) next);
                if (pass < 1) {
                    verificationPasses.put(next, pass + 1);
                    verifyChunks.put(next, now + 4000);
                } else {
                    verificationPasses.remove(next);
                }
            } else {
                dirtyChunks.remove(next);
                sendLevelChunk((int) (next >> 32), (int) (long) next);
                verificationPasses.put(next, 0);
                verifyChunks.put(next, now + 2000);
            }
            budget--;
        }
    }

    private Long nearestDueChunk(Map<Long, Long> queue, long now) {
        int centerX = playerPosition.getX() >> 4;
        int centerZ = playerPosition.getZ() >> 4;
        Long best = null;
        long bestDistance = Long.MAX_VALUE;
        for (Map.Entry<Long, Long> entry : queue.entrySet()) {
            if (entry.getValue() > now) {
                continue;
            }
            long dx = (int) (entry.getKey() >> 32) - centerX;
            long dz = (int) (long) entry.getKey() - centerZ;
            long distance = dx * dx + dz * dz;
            if (distance < bestDistance) {
                bestDistance = distance;
                best = entry.getKey();
            }
        }
        return best;
    }

    /**
     * Sends one full Bedrock chunk column built from the retained Hytale
     * sections: subchunk v9 paletted storages with hashed block network IDs,
     * then uniform biome storages. Replaces the old empty-chunk plus
     * block-by-block update flood that left holes in the world.
     */
    private void sendLevelChunk(int chunkX, int chunkZ) {
        java.io.ByteArrayOutputStream data = new java.io.ByteArrayOutputStream();
        int subChunkCount = 24;
        for (int subY = -4; subY < -4 + subChunkCount; subY++) {
            writeSubChunk(data, chunkX, subY, chunkZ);
        }
        // Biome data in the same shape as the old empty-chunk payload that
        // the client accepted: one uniform biome storage, carry-over
        // markers for the remaining subchunks, then the border byte.
        // Storage header is (bits << 1) | isRuntime; on the network the
        // runtime bit must be 1, including for uniform (0-bit) storages.
        // A 0 header tells the client to parse disk-format NBT entries,
        // which crashed it while loading the first chunk.
        data.write(1);
        writeVarInt(data, 1);
        for (int i = 1; i < subChunkCount; i++) {
            data.write((127 << 1) | 1);
        }
        data.write(0);

        LevelChunkPacket chunk = new LevelChunkPacket();
        chunk.setDimension(0);
        chunk.setChunkX(chunkX);
        chunk.setChunkZ(chunkZ);
        chunk.setSubChunksLength(subChunkCount);
        chunk.setData(Unpooled.wrappedBuffer(data.toByteArray()));
        chunk.setCachingEnabled(false);
        session.sendPacket(chunk);
    }

    private void writeSubChunk(java.io.ByteArrayOutputStream data, int chunkX, int subY, int chunkZ) {
        int[] runtimeIds = new int[4096];
        java.util.Map<Integer, Integer> palette = new java.util.LinkedHashMap<>();
        int airId = blockRegistry.air().getRuntimeId();
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                for (int y = 0; y < 16; y++) {
                    int worldX = chunkX * 16 + x;
                    int worldY = subY * 16 + y;
                    int worldZ = chunkZ * 16 + z;
                    // Chunk cells render one block +x from their stored position
                    // (stair stored at x=824 rendered at x=825), so read the
                    // stored cell one step -x when building the chunk.
                    int runtimeId = runtimeIdAt(worldX, worldY, worldZ, airId);
                    int index = (x << 8) | (z << 4) | y;
                    runtimeIds[index] = palette.computeIfAbsent(runtimeId, k -> palette.size());
                }
            }
        }
        data.write(9);
        data.write(2);
        data.write(subY);
        writePalettedStorage(data, runtimeIds, palette);
        // Second layer (waterlogging): uniform air. Header 1 = 0 bits
        // with the network runtime bit set (see sendLevelChunk).
        data.write(1);
        writeVarInt(data, blockRegistry.air().getRuntimeId());
    }

    private int runtimeIdAt(int worldX, int worldY, int worldZ, int airId) {
        ChunkSectionPos section = new ChunkSectionPos(
                Math.floorDiv(worldX, 32), Math.floorDiv(worldY, 32), Math.floorDiv(worldZ, 32));
        int[] blocks = blockSections.get(section);
        if (blocks == null) {
            return airId;
        }
        int index = Math.floorMod(worldY, 32) * 1024
                + Math.floorMod(worldZ, 32) * 32
                + Math.floorMod(worldX, 32);
        int[] rotations = blockRotations.get(section);
        int rotation = rotations == null ? 0 : rotations[index];
        BlockDefinition definition = blockRegistry.get(blocks[index], rotation);
        if (definition == null) {
            if (blocks[index] != BlockType.EMPTY_ID) {
                missingDefinitionCells++;
            }
            return airId;
        }
        if (rotation != 0 && !blockRegistry.hasExactRotation(blocks[index], rotation)) {
            fallbackRotationCells++;
        }
        return definition.getRuntimeId();
    }

    private static void writePalettedStorage(
            java.io.ByteArrayOutputStream data,
            int[] indices,
            java.util.Map<Integer, Integer> palette
    ) {
        if (palette.size() == 1) {
            // Uniform storage: 0 bits, but the network runtime bit stays 1.
            data.write(1);
            writeVarInt(data, palette.keySet().iterator().next());
            return;
        }
        int bits = 1;
        while ((1 << bits) < palette.size()) {
            bits++;
        }
        // Only 1, 2, 3, 4, 5, 6, 8 and 16 bits per index are valid.
        if (bits == 7) {
            bits = 8;
        } else if (bits > 8) {
            bits = 16;
        }
        data.write((bits << 1) | 1);
        int perWord = 32 / bits;
        int words = (4096 + perWord - 1) / perWord;
        for (int word = 0; word < words; word++) {
            int packed = 0;
            for (int i = 0; i < perWord; i++) {
                int index = word * perWord + i;
                if (index < 4096) {
                    packed |= indices[index] << (i * bits);
                }
            }
            data.write(packed & 0xff);
            data.write((packed >>> 8) & 0xff);
            data.write((packed >>> 16) & 0xff);
            data.write((packed >>> 24) & 0xff);
        }
        writeVarInt(data, palette.size());
        for (int runtimeId : palette.keySet()) {
            writeVarInt(data, runtimeId);
        }
    }

    private static void writeVarInt(java.io.ByteArrayOutputStream data, int value) {
        int zigzag = (value << 1) ^ (value >> 31);
        while ((zigzag & ~0x7f) != 0) {
            data.write((zigzag & 0x7f) | 0x80);
            zigzag >>>= 7;
        }
        data.write(zigzag);
    }

    // Payload layout adapted from GeyserMC's MIT-licensed ChunkUtils; see LICENSE-GEYSERMC.
    // Create Void Chunks [Only Air]
    private static byte[] createEmptyChunkData() {
        byte[] emptyBiomeData = {1, 0};
        int subChunkCount = 24;
        byte[] data = Arrays.copyOf(emptyBiomeData, emptyBiomeData.length + subChunkCount);
        byte carryBiomeMarker = (byte) ((127 << 1) | 1);
        Arrays.fill(data, emptyBiomeData.length, data.length - 1, carryBiomeMarker);
        data[data.length - 1] = 0;
        return data;
    }

    //Is Disconnect Player
    @Override
    public void onDisconnect(CharSequence reason) {
        onlineConnections.remove(this);
        hytaleWorldJoined = false;
        hytaleReady = false;
        LOGGER.atInfo().log(
                "Bedrock session from " + session.getSocketAddress()
                        + " closed during " + stage + (reason == null ? "" : ": " + reason)
        );
        if (hytaleChannel != null && hytaleChannel.isOpen()) {
            hytaleChannel.close();
        }
    }

    //Connection Settings
    private PacketSignal handleNetworkSettings(RequestNetworkSettingsPacket packet) {
        if (stage != Stage.NETWORK_SETTINGS) {
            return disconnect("Invalid Bedrock login sequence.");
        }
        if (packet.getProtocolVersion() != Bedrock_v2259.CODEC.getProtocolVersion()) {
            return disconnect(
                    "Unsupported Bedrock protocol " + packet.getProtocolVersion()
                            + "; expected " + Bedrock_v2259.CODEC.getProtocolVersion()
                            + " (Minecraft Bedrock 26.70)."
            );
        }

        LOGGER.atInfo().log("Bedrock client protocol accepted from " + session.getSocketAddress());
        session.setCodec(Bedrock_v2259.CODEC);
        // InventoryTransaction decoding looks the clicked block up in this
        // registry; without it the decoder NPEs and drops the session.
        session.getPeer().getCodecHelper().setBlockDefinitions(blockRegistry);

        NetworkSettingsPacket settings = new NetworkSettingsPacket();
        settings.setCompressionAlgorithm(PacketCompressionAlgorithm.ZLIB);
        settings.setCompressionThreshold(512);
        session.sendPacketImmediately(settings);
        session.setCompression(PacketCompressionAlgorithm.ZLIB);

        stage = Stage.LOGIN;
        return PacketSignal.HANDLED;
    }

    //Login [Only -> Online]
    private PacketSignal handleLogin(LoginPacket packet) {
        if (stage != Stage.LOGIN) {
            return disconnect("Invalid Bedrock login sequence.");
        }
        if (packet.getProtocolVersion() != Bedrock_v2259.CODEC.getProtocolVersion()) {
            return disconnect("Unsupported Bedrock protocol version.");
        }

        try {
            if (packet.getAuthPayload().getAuthType() == AuthType.GUEST) {
                return disconnect("Guest/split-screen Bedrock accounts are not supported.");
            }

            ChainValidationResult validation = EncryptionUtils.validatePayload(packet.getAuthPayload());
            if (!validation.signed() && !config.isAllowOfflineBedrock()) {
                return disconnect("Bedrock account authentication could not be verified.");
            }

            ChainValidationResult.IdentityData identity = validation.identityClaims().extraData;
            if (identity.displayName == null || identity.displayName.isBlank()) {
                return disconnect("Bedrock login did not provide a player name.");
            }
            if ((identity.xuid == null || identity.xuid.isBlank()) && !config.isAllowOfflineBedrock()) {
                return disconnect("Bedrock login did not provide a verified player identity.");
            }

            byte[] clientData = EncryptionUtils.verifyClientData(
                    packet.getClientJwt(),
                    validation.identityClaims().parsedIdentityPublicKey()
            );
            if (clientData == null) {
                return disconnect("Bedrock client identity signature is invalid.");
            }

            uuid = identity.identity != null
                    ? identity.identity
                    : identity.xuid != null && !identity.xuid.isBlank()
                            ? UUID.nameUUIDFromBytes(
                                    ("bedrock:" + identity.xuid).getBytes(java.nio.charset.StandardCharsets.UTF_8)
                            )
                            : UUID.nameUUIDFromBytes(
                                    ("bedrock:offline:" + identity.displayName.toLowerCase(Locale.ROOT))
                                            .getBytes(java.nio.charset.StandardCharsets.UTF_8)
                            );
            bedrockUsername = identity.displayName;

            KeyPair serverKeyPair = EncryptionUtils.createKeyPair();
            byte[] token = EncryptionUtils.generateRandomToken();
            ServerToClientHandshakePacket handshake = new ServerToClientHandshakePacket();
            handshake.setJwt(EncryptionUtils.createHandshakeJwt(serverKeyPair, token));
            session.sendPacketImmediately(handshake);
            session.enableEncryption(EncryptionUtils.getSecretKey(
                    serverKeyPair.getPrivate(),
                    validation.identityClaims().parsedIdentityPublicKey(),
                    token
            ));

            stage = Stage.ENCRYPTION_HANDSHAKE;
            LOGGER.atInfo().log(
                    (validation.signed() ? "Verified" : "Accepted unverified")
                            + " Bedrock identity and enabled encryption for " + session.getSocketAddress()
            );
            return PacketSignal.HANDLED;
        } catch (Exception e) {
            LOGGER.atSevere().log(
                    "Bedrock authentication failed for " + session.getSocketAddress()
                            + " (" + e.getClass().getSimpleName() + ")"
            );
            return disconnect("Bedrock authentication failed.");
        }
    }

    //Encryption And Packets
    private PacketSignal handleHandshake() {
        if (stage != Stage.ENCRYPTION_HANDSHAKE) {
            return disconnect("Invalid Bedrock encryption handshake.");
        }

        PlayStatusPacket status = new PlayStatusPacket();
        status.setStatus(PlayStatusPacket.Status.LOGIN_SUCCESS);
        session.sendPacket(status);

        session.sendPacket(resourcePacks.createInfoPacket());
        stage = Stage.RESOURCE_PACKS;
        LOGGER.atInfo().log(
                "Bedrock login completed; offered " + resourcePacks.size()
                        + " resource pack(s) to " + session.getSocketAddress()
        );
        return PacketSignal.HANDLED;
    }

    //Server Resource Response
    private PacketSignal handleResourcePackResponse(ResourcePackClientResponsePacket packet) {
        if (stage != Stage.RESOURCE_PACKS) {
            return disconnect("Unexpected resource pack response.");
        }

        switch (packet.getStatus()) {
            case REFUSED -> {
                return disconnect("The Bedrock resource pack request was refused.");
            }
            case SEND_PACKS -> {
                LOGGER.atInfo().log(
                        "Bedrock client requested " + packet.getPackIds().size()
                                + " resource pack(s) from " + session.getSocketAddress()
                );
                for (String id : packet.getPackIds()) {
                    BedrockResourcePacks.Pack pack = resourcePacks.findByProtocolId(id);
                    if (pack == null) {
                        return disconnect("The client requested an unknown resource pack.");
                    }
                    session.sendPacket(resourcePacks.createDataInfoPacket(pack));
                }
            }
            case HAVE_ALL_PACKS -> {
                LOGGER.atInfo().log("Bedrock client has all resource packs: " + session.getSocketAddress());
                session.sendPacket(resourcePacks.createStackPacket());
                resourcePackStackSent = true;
            }
            case COMPLETED -> {
                if (!resourcePackStackSent) {
                    return disconnect("Resource pack exchange completed out of order.");
                }
                LOGGER.atInfo().log("Bedrock resource pack exchange completed: " + session.getSocketAddress());
                startGame();
            }
            case NONE -> {
                return disconnect("Invalid resource pack response.");
            }
        }
        return PacketSignal.HANDLED;
    }

    //response from the chunk resources
    private PacketSignal handleResourcePackChunk(ResourcePackChunkRequestPacket packet) {
        if (stage != Stage.RESOURCE_PACKS) {
            return disconnect("Unexpected resource pack chunk request.");
        }
        try {
            session.sendPacket(resourcePacks.createChunkPacket(packet));
        } catch (Exception e) {
            LOGGER.atSevere().log(
                    "Failed to send Bedrock resource pack chunk to " + session.getSocketAddress()
                            + " (" + e.getClass().getSimpleName() + "): " + e.getMessage()
            );
            return disconnect("Failed to read the requested resource pack.");
        }
        return PacketSignal.HANDLED;
    }

    //Iniciar Secuencia de Inicio
    private void startGame() {
        if (stage != Stage.RESOURCE_PACKS) {
            session.disconnect("Invalid Bedrock game start sequence.");
            return;
        }

        JigsawStructureDataPacket jigsawData = new JigsawStructureDataPacket();
        jigsawData.setJigsawStructureDataTag(NbtMap.fromMap(Map.of(
                "processors", NbtList.EMPTY,
                "template_pools", NbtList.EMPTY,
                "jigsaws", NbtList.EMPTY,
                "structure_sets", NbtList.EMPTY
        )));
        session.sendPacket(jigsawData);

        session.sendPacket(voxelShapesPacket());

        StartGamePacket start = new StartGamePacket();
        start.setUniqueEntityId(1);
        start.setRuntimeEntityId(1);
        start.setPlayerGameType(GameType.SURVIVAL);
        start.setPlayerPosition(Vector3f.from(0, 64, 0));
        start.setRotation(Vector2f.from(0, 0));
        start.setSeed(-1);
        start.setSpawnBiomeType(SpawnBiomeType.DEFAULT);
        start.setCustomBiomeName("");
        start.setDimensionId(0);
        start.setGeneratorId(1);
        start.setLevelGameType(GameType.SURVIVAL);
        start.setDifficulty(1);
        start.setDefaultSpawn(org.cloudburstmc.math.vector.Vector3i.from(0, 64, 0));
        start.setAchievementsDisabled(true);
        start.setEduEditionOffers(0);
        start.setEduFeaturesEnabled(false);
        start.setMultiplayerGame(true);
        start.setBroadcastingToLan(false);
        start.setXblBroadcastMode(GamePublishSetting.PUBLIC);
        start.setPlatformBroadcastMode(GamePublishSetting.PUBLIC);
        start.setCommandsEnabled(false);
        start.setTexturePacksRequired(false);
        start.setDefaultPlayerPermission(PlayerPermission.MEMBER);
        start.setLevelId("HyDustryProtocol");
        start.setLevelName("HyDustryProtocol");
        start.setVanillaVersion(Bedrock_v2259.CODEC.getMinecraftVersion());
        start.setPlayerPropertyData(org.cloudburstmc.nbt.NbtMap.EMPTY);
        start.setChatRestrictionLevel(org.cloudburstmc.protocol.bedrock.data.ChatRestrictionLevel.NONE);
        start.setEducationProductionId("");
        start.setPremiumWorldTemplateId("");
        start.setMultiplayerCorrelationId("");
        start.setServerEngine("HyDustryProtocol");
        start.setWorldTemplateId(new UUID(0, 0));
        start.setServerId("");
        start.setScenarioId("");
        start.setWorldId("");
        start.setOwnerId("");
        start.setForceExperimentalGameplay(OptionalBoolean.empty());
        start.getBlockProperties().addAll(blockRegistry.blockProperties());
        start.setBlockNetworkIdsHashed(true);
        start.getExperiments().add(new ExperimentData("data_driven_items", true));
        start.getExperiments().add(new ExperimentData("upcoming_creator_features", true));
        start.getExperiments().add(new ExperimentData("experimental_molang_features", true));
        start.setExperimentsPreviouslyToggled(true);
        session.sendPacket(start);

        session.sendPacket(new ItemComponentPacket());
        sendInitialRegistries();

        UpdateAttributesPacket attributes = new UpdateAttributesPacket();
        attributes.setRuntimeEntityId(1);
        attributes.getAttributes().addAll(List.of(
                new AttributeData("minecraft:health", 0, 20, 20),
                new AttributeData("minecraft:player.hunger", 0, 20, 20),
                new AttributeData("minecraft:player.saturation", 0, 20, 5),
                new AttributeData("minecraft:movement", 0, 3.4028235e38f, 0.1f),
                new AttributeData("minecraft:underwater_movement", 0, 3.4028235e38f, 0.02f),
                new AttributeData("minecraft:lava_movement", 0, 3.4028235e38f, 0.02f),
                new AttributeData("minecraft:jump_strength", 0, 3.4028235e38f, 0.42f),
                new AttributeData("minecraft:knockback_resistance", 0, 1, 0),
                new AttributeData("minecraft:absorption", 0, 16, 0),
                new AttributeData("minecraft:player.experience", 0, 1, 0),
                new AttributeData("minecraft:player.level", 0, 24791, 0)
        ));
        attributes.setTick(0);
        session.sendPacket(attributes);

        PlayStatusPacket status = new PlayStatusPacket();
        status.setStatus(PlayStatusPacket.Status.PLAYER_SPAWN);
        session.sendPacket(status);
        updateEmptyChunks(playerPosition);

        try {
            String username = config.getPlayerPrefix().replace(" ",  "") + "" + bedrockUsername;
            LOGGER.atInfo().log("Creating Hytale player for Bedrock session " + session.getSocketAddress());
            hytaleChannel = HytaleClientChannel.create(session, this::handleHytalePacket);
            hytaleChannel.startSetup(uuid, username);
            stage = Stage.PLAY;
            onlineConnections.add(this);
            LOGGER.atInfo().log("Hytale player channel created for " + session.getSocketAddress());
        } catch (Exception e) {
            LOGGER.atSevere().log(
                    "Failed to create Hytale player for " + session.getSocketAddress()
                            + " (" + e.getClass().getSimpleName() + "): " + e.getMessage()
            );
            session.disconnect("Failed to create the Hytale player.");
        }
    }

    private void sendInitialRegistries() {
        BiomeDefinitionListPacket biomes = new BiomeDefinitionListPacket();
        biomes.setBiomes(AIR_WORLD_BIOMES);
        session.sendPacket(biomes);

        AvailableEntityIdentifiersPacket entities = new AvailableEntityIdentifiersPacket();
        entities.setIdentifiers(NbtMap.builder()
                .putList("idlist", NbtType.COMPOUND, List.of(PLAYER_ENTITY_IDENTIFIER))
                .build());
        session.sendPacket(entities);

        CameraPresetsPacket cameraPresets = new CameraPresetsPacket();
        for (String presetId : List.of(
                "minecraft:first_person",
                "minecraft:free",
                "minecraft:third_person",
                "minecraft:third_person_front"
        )) {
            cameraPresets.getPresets().add(
                    CameraPreset.builder().identifier(presetId).build()
            );
        }
        session.sendPacket(cameraPresets);

        session.sendPacket(new CreativeContentPacket());

        SetCommandsEnabledPacket commands = new SetCommandsEnabledPacket();
        commands.setCommandsEnabled(false);
        session.sendPacket(commands);
    }

    private PacketSignal handleMovement(PlayerAuthInputPacket packet) {
        if (stage != Stage.PLAY || !hytaleWorldJoined || hytaleChannel == null) {
            return PacketSignal.HANDLED;
        }
        markHytaleGameplayReady();
        pumpBlockUpdates();
        pumpChunks();
        if (!ownPositionSynced && pendingTeleportAckId == null) {
            return PacketSignal.HANDLED;
        }

        Vector3f position = packet.getPosition();
        Vector3f rotation = packet.getRotation();
        if (position == null || rotation == null) {
            return disconnect("Invalid Bedrock movement packet.");
        }
        playerPosition = Vector3i.from(
                (int) Math.floor(position.getX()),
                (int) Math.floor(position.getY() - BEDROCK_EYE_HEIGHT),
                (int) Math.floor(position.getZ())
        );
        updateEmptyChunks(playerPosition);
        pumpChunks();

        var inputs = packet.getInputData();
        MovementStates movement = new MovementStates();
        movement.jumping = inputs.contains(PlayerAuthInputData.JUMPING)
                || inputs.contains(PlayerAuthInputData.JUMP_DOWN);
        movement.sprinting = inputs.contains(PlayerAuthInputData.SPRINTING)
                || inputs.contains(PlayerAuthInputData.SPRINT_DOWN);
        movement.crouching = inputs.contains(PlayerAuthInputData.SNEAKING)
                || inputs.contains(PlayerAuthInputData.SNEAK_DOWN);
        movement.onGround = inputs.contains(PlayerAuthInputData.VERTICAL_COLLISION);
        movement.horizontalIdle = packet.getMotion() == null
                || (packet.getMotion().getX() == 0 && packet.getMotion().getY() == 0);

        float yawDegrees = rotation.getY();
        float pitchDegrees = rotation.getX();
        float yaw = (float) Math.toRadians(180.0f - yawDegrees);
        float pitch = (float) Math.toRadians(-pitchDegrees);
        Direction look = new Direction(yaw, pitch, 0);
        Direction body = new Direction(yaw, 0, 0);
        Position hytalePosition = new Position(
                position.getX(),
                position.getY() - BEDROCK_EYE_HEIGHT,
                position.getZ()
        );
        TeleportAck teleportAck = null;
        if (pendingTeleportAckId != null) {
            // The Bedrock position in this packet may still be the pre-teleport
            // one; acknowledge with the position Hytale teleported us to.
            teleportAck = new TeleportAck(pendingTeleportAckId);
            if (pendingTeleportPosition != null) {
                hytalePosition = pendingTeleportPosition;
            }
            pendingTeleportAckId = null;
            pendingTeleportPosition = null;
        }

        hytaleChannel.send(new ClientMovement(
                movement,
                null,
                hytalePosition,
                body,
                look,
                teleportAck,
                null,
                null,
                0,
                null
        ));
        return PacketSignal.HANDLED;
    }

    private PacketSignal handleChat(TextPacket packet) {
        if (stage != Stage.PLAY || !hytaleWorldJoined || hytaleChannel == null) {
            LOGGER.atWarning().log(
                    "Ignoring Bedrock chat from " + session.getSocketAddress()
                            + " because the Hytale player has not joined a world yet"
            );
            return PacketSignal.HANDLED;
        }
        if (packet.getType() != TextPacket.Type.CHAT) {
            return PacketSignal.HANDLED;
        }
        markHytaleGameplayReady();

        String message = packet.getMessage();
        if (message != null && !message.isBlank()) {
            hytaleChannel.send(new ChatMessage(message));
        }
        return PacketSignal.HANDLED;
    }

    private void markHytaleGameplayReady() {
        if (hytaleReady || hytaleChannel == null) {
            return;
        }
        hytaleChannel.send(new com.hypixel.hytale.protocol.packets.player.ClientReady(false, true));
        hytaleReady = true;
        LOGGER.atInfo().log("Bedrock player is ready for Hytale gameplay: " + session.getSocketAddress());
    }

    private void handleHytalePacket(com.hypixel.hytale.protocol.Packet packet) {
        if (packet instanceof com.hypixel.hytale.protocol.packets.interface_.ServerInfo) {
            LOGGER.atInfo().log("Hytale setup requested assets for " + session.getSocketAddress());
            hytaleChannel.send(new com.hypixel.hytale.protocol.packets.setup.RequestAssets(
                    new com.hypixel.hytale.protocol.Asset[0]
            ));
            hytaleChannel.send(new com.hypixel.hytale.protocol.packets.setup.ViewRadius(64));
        } else if (packet instanceof WorldLoadFinished) {
            if (!hytaleSetupFinalized) {
                LOGGER.atInfo().log("Hytale assets loaded; finalizing player setup for " + session.getSocketAddress());
                hytaleSetupFinalized = true;
                hytaleChannel.send(new com.hypixel.hytale.protocol.packets.setup.SetupFinalize());
            }
        } else if (packet instanceof com.hypixel.hytale.protocol.packets.player.JoinWorld) {
            LOGGER.atInfo().log("Hytale world joined for " + session.getSocketAddress());
            hytaleChannel.send(new com.hypixel.hytale.protocol.packets.player.ClientReady(true, false));
            hytaleWorldJoined = true;
        } else if (packet instanceof ClientTeleport teleport) {
            handleClientTeleport(teleport);
        } else if (packet instanceof SetChunk chunk) {
            handleSetChunk(chunk);
        } else if (packet instanceof ServerSetBlock block) {
            handleSetBlock(block);
        } else if (packet instanceof ServerSetBlocks blocks) {
            handleSetBlocks(blocks);
        } else if (packet instanceof EntityUpdates entities) {
            handleEntityUpdates(entities);
        } else if (packet instanceof AddToServerPlayerList playerList) {
            sendPlayerListAdd(playerList.players);
        } else if (packet instanceof RemoveFromServerPlayerList playerList) {
            sendPlayerListRemove(playerList.players);
        } else if (packet instanceof ServerMessage serverMessage) {
            sendHytaleMessage(serverMessage.message);
        }
    }

    private void handleSetChunk(SetChunk packet) {
        ChunkSectionPos section = new ChunkSectionPos(packet.x, packet.y, packet.z);
        int[] blocks;
        int[] rotations = new int[32 * 32 * 32];
        if (packet.data == null) {
            blocks = new int[32 * 32 * 32];
            Arrays.fill(blocks, BlockType.EMPTY_ID);
        } else {
            try {
                HytaleBlockSectionDecoder.DecodedSection decoded =
                        HytaleBlockSectionDecoder.decode(packet.data);
                blocks = decoded.blocks();
                rotations = decoded.rotations();
            } catch (IOException e) {
                LOGGER.atSevere().log(
                        "Could not decode Hytale chunk section " + packet.x + "," + packet.y + "," + packet.z
                                + " for " + session.getSocketAddress() + ": " + e.getMessage()
                );
                return;
            }
        }

        blockSections.put(section, blocks);
        blockRotations.put(section, rotations);
        // Diagnostic: is the rotation palette arriving with values, or
        // is every cell decoding as rotation 0 on world load?
        java.util.Set<Integer> distinctRotations = new java.util.TreeSet<>();
        int rotatedCells = 0;
        for (int rotation : rotations) {
            distinctRotations.add(rotation);
            if (rotation != 0) {
                rotatedCells++;
            }
        }
        if (rotatedCells > 0) {
            LOGGER.atInfo().log("SetChunk section " + section.x() + "," + section.y()
                    + "," + section.z() + ": " + rotatedCells
                    + " rotated cell(s), rotations=" + distinctRotations);
        }
        for (int dx = 0; dx < 2; dx++) {
            for (int dz = 0; dz < 2; dz++) {
                int chunkX = section.x() * 2 + dx;
                int chunkZ = section.z() * 2 + dz;
                long key = chunkKey(chunkX, chunkZ);
                if (activeChunkPositions.contains(key)) {
                    // Wait briefly for the rest of this column's sections;
                    // each new section resets the quiet period.
                    markChunkDirty(key, 250);
                }
            }
        }
    }

    private void handleSetBlock(ServerSetBlock packet) {
        updateBlockAt(packet.x, packet.y, packet.z,
                packet.filler != 0 ? BlockType.EMPTY_ID : packet.blockId,
                packet.rotation & 63);
    }

    private void handleSetBlocks(ServerSetBlocks packet) {
        if (packet.cmds == null) {
            return;
        }
        for (SetBlockCmd command : packet.cmds) {
            if (command == null || command.index < 0 || command.index >= 32 * 32 * 32) {
                LOGGER.atWarning().log("Ignoring an invalid Hytale SetBlockCmd index");
                continue;
            }
            int localX = command.index % 32;
            int localZ = (command.index / 32) % 32;
            int localY = command.index / 1024;
            updateBlockAt(
                    packet.x * 32 + localX,
                    packet.y * 32 + localY,
                    packet.z * 32 + localZ,
                    command.filler != 0 ? BlockType.EMPTY_ID : command.blockId,
                    command.rotation & 63
            );
        }
    }

    private void updateBlockAt(int x, int y, int z, int hytaleBlockId, int yaw) {
        ChunkSectionPos section = new ChunkSectionPos(Math.floorDiv(x, 32), Math.floorDiv(y, 32), Math.floorDiv(z, 32));
        int localX = Math.floorMod(x, 32);
        int localY = Math.floorMod(y, 32);
        int localZ = Math.floorMod(z, 32);
        int index = localY * 1024 + localZ * 32 + localX;
        int[] blocks = blockSections.get(section);
        if (blocks != null) {
            blocks[index] = hytaleBlockId;
        }
        int[] rotations = blockRotations.get(section);
        if (rotations != null) {
            rotations[index] = yaw;
        }

        Vector3i position = Vector3i.from(x, y, z);
        int chunkX = x >> 4;
        int chunkZ = z >> 4;
        if (activeChunkPositions.contains(chunkKey(chunkX, chunkZ))) {
            sendMappedBlock(section, position, hytaleBlockId, yaw);
        }
    }

    private void renderSection(ChunkSectionPos section, int[] blocks, Set<Long> onlyChunkPositions) {
        for (int index = 0; index < blocks.length; index++) {
            int[] rotations = blockRotations.get(section);
            int yaw = rotations == null ? 0 : rotations[index];
            BlockDefinition definition = blockRegistry.get(blocks[index], yaw);
            if (definition == null) {
                continue;
            }
            int x = section.x() * 32 + (index & 31);
            int z = section.z() * 32 + ((index >>> 5) & 31);
            int y = section.y() * 32 + (index >>> 10);
            long bedrockChunk = chunkKey(x >> 4, z >> 4);
            if (!activeChunkPositions.contains(bedrockChunk)
                    || (onlyChunkPositions != null && !onlyChunkPositions.contains(bedrockChunk))) {
                continue;
            }
            Vector3i blockPosition = Vector3i.from(x, y, z);
            int blockId = blocks[index];
            pendingBlockUpdates.add(() -> sendMappedBlock(section, blockPosition, blockId, yaw));
        }
    }

    private void sendMappedBlock(ChunkSectionPos section, Vector3i position, int hytaleBlockId, int yaw) {
        Set<Vector3i> rendered = renderedBlocks.computeIfAbsent(section, unused -> new HashSet<>());
        BlockDefinition definition = blockRegistry.get(hytaleBlockId, yaw);
        if (definition == null) {
            if (rendered.remove(position)) {
                sendBlockUpdate(position, blockRegistry.air());
            }
            return;
        }
        sendBlockUpdate(position, definition);
        rendered.add(position);
    }

    private void clearRenderedSection(ChunkSectionPos section) {
        Set<Vector3i> rendered = renderedBlocks.remove(section);
        if (rendered == null) {
            return;
        }
        for (Vector3i position : rendered) {
            if (activeChunkPositions.contains(chunkKey(position.getX() >> 4, position.getZ() >> 4))) {
                sendBlockUpdate(position, blockRegistry.air());
            }
        }
    }

    private void pumpBlockUpdates() {
        int budget = 4000;
        Runnable update;
        while (budget-- > 0 && (update = pendingBlockUpdates.poll()) != null) {
            update.run();
        }
    }

    private void sendBlockUpdate(Vector3i position, BlockDefinition definition) {
        UpdateBlockPacket update = new UpdateBlockPacket();
        update.setBlockPosition(position);
        update.setDefinition(definition);
        update.setDataLayer(0);
        update.getFlags().addAll(UpdateBlockPacket.FLAG_ALL);
        session.sendPacket(update);
    }

    private boolean sectionIsVisible(ChunkSectionPos section) {
        int firstChunkX = section.x() * 2;
        int firstChunkZ = section.z() * 2;
        return activeChunkPositions.contains(chunkKey(firstChunkX, firstChunkZ))
                || activeChunkPositions.contains(chunkKey(firstChunkX + 1, firstChunkZ))
                || activeChunkPositions.contains(chunkKey(firstChunkX, firstChunkZ + 1))
                || activeChunkPositions.contains(chunkKey(firstChunkX + 1, firstChunkZ + 1));
    }

    private static long chunkKey(int x, int z) {
        return ((long) x << 32) | (z & 0xffff_ffffL);
    }

    private void handleEntityUpdates(EntityUpdates packet) {
        if (packet.removed != null) {
            for (int entityId : packet.removed) {
                removeRemotePlayer(entityId);
            }
        }
        if (packet.updates == null) {
            return;
        }
        for (com.hypixel.hytale.protocol.EntityUpdate update : packet.updates) {
            if (update == null) {
                continue;
            }
            RemotePlayerState player = remotePlayers.computeIfAbsent(
                    update.networkId,
                    RemotePlayerState::new
            );
            if (update.updates != null) {
                for (ComponentUpdate component : update.updates) {
                    if (component instanceof TransformUpdate transformUpdate) {
                        player.transform = transformUpdate.transform;
                    } else if (component instanceof NameplateUpdate nameplateUpdate) {
                        player.name = nameplateUpdate.text;
                    } else if (component instanceof PlayerSkinUpdate) {
                        player.isPlayer = true;
                    }
                }
            }
            updateRemotePlayer(player);
        }
    }

    private void updateRemotePlayer(RemotePlayerState player) {
        if (!player.isPlayer || player.transform == null || player.transform.position == null) {
            return;
        }
        String playerName = player.name == null || player.name.isBlank()
                ? "Hytale-" + Integer.toUnsignedString(player.entityId)
                : player.name;
        UUID playerUuid = hytalePlayerUuids.get(playerName);
        if (playerUuid == null) {
            playerUuid = UUID.nameUUIDFromBytes(
                    ("hytale-entity:" + player.entityId).getBytes(java.nio.charset.StandardCharsets.UTF_8)
            );
        }
        if (isOwnHytalePlayer(playerName, playerUuid)) {
            sendRemoveRemotePlayer(player);
            if (!ownPositionSynced) {
                syncBedrockPlayer(player.transform);
            }
            return;
        }

        if (player.spawned && (player.uuid == null || !player.uuid.equals(playerUuid))) {
            sendRemoveRemotePlayer(player);
        }
        player.name = playerName;
        player.uuid = playerUuid;

        Position position = player.transform.position;
        Direction body = player.transform.bodyOrientation;
        Direction look = player.transform.lookOrientation;
        float yaw = body == null ? 0 : (float) Math.toDegrees(180.0 - body.yaw);
        float pitch = look == null ? 0 : (float) -Math.toDegrees(look.pitch);
        Vector3f bedrockPosition = Vector3f.from(
                (float) position.x,
                (float) position.y,
                (float) position.z
        );
        Vector3f bedrockRotation = Vector3f.from(pitch, yaw, yaw);

        if (player.spawned) {
            MoveEntityAbsolutePacket move = new MoveEntityAbsolutePacket();
            move.setRuntimeEntityId(player.runtimeEntityId());
            // AddPlayer takes feet level, but player movement packets take
            // eye level; without this the remote player sinks 1.62 blocks.
            move.setPosition(Vector3f.from(
                    bedrockPosition.getX(),
                    (float) (bedrockPosition.getY() + BEDROCK_EYE_HEIGHT),
                    bedrockPosition.getZ()
            ));
            move.setRotation(bedrockRotation);
            move.setOnGround(false);
            move.setTeleported(false);
            move.setForceMove(false);
            move.setForceCompletion(false);
            session.sendPacket(move);
            return;
        }

        ensureRemotePlayerListEntry(player);
        AddPlayerPacket add = new AddPlayerPacket();
        add.setUniqueEntityId(player.runtimeEntityId());
        add.setRuntimeEntityId(player.runtimeEntityId());
        add.setUuid(playerUuid);
        add.setUsername(playerName);
        add.setPosition(bedrockPosition);
        add.setMotion(Vector3f.ZERO);
        add.setRotation(bedrockRotation);
        add.setHand(ItemData.AIR);
        add.setBuildPlatform(BuildPlatform.UNKNOWN);
        add.setDeviceId("");
        add.setPlatformChatId("");
        add.setPlayerPermission(PlayerPermission.MEMBER);
        add.setGameType(GameType.SURVIVAL);
        session.sendPacket(add);
        player.spawned = true;
    }

    private void handleClientTeleport(ClientTeleport teleport) {
        if (teleport.modelTransform == null || teleport.modelTransform.position == null) {
            return;
        }
        pendingTeleportAckId = teleport.teleportId;
        pendingTeleportPosition = teleport.modelTransform.position;
        syncBedrockPlayer(teleport.modelTransform);
        LOGGER.atInfo().log(
                "Synced Bedrock player to Hytale teleport position "
                        + teleport.modelTransform.position.x + ", "
                        + teleport.modelTransform.position.y + ", "
                        + teleport.modelTransform.position.z
                        + " for " + session.getSocketAddress()
        );
    }

    private void syncBedrockPlayer(ModelTransform transform) {
        if (transform == null || transform.position == null) {
            return;
        }
        Position position = transform.position;
        Direction body = transform.bodyOrientation;
        Direction look = transform.lookOrientation;
        float yaw = body == null ? 0 : (float) Math.toDegrees(180.0 - body.yaw);
        float pitch = look == null ? 0 : (float) -Math.toDegrees(look.pitch);

        MovePlayerPacket move = new MovePlayerPacket();
        move.setRuntimeEntityId(1);
        move.setPosition(Vector3f.from(
                (float) position.x,
                (float) (position.y + BEDROCK_EYE_HEIGHT),
                (float) position.z
        ));
        move.setRotation(Vector3f.from(pitch, yaw, yaw));
        move.setMode(MovePlayerPacket.Mode.TELEPORT);
        move.setOnGround(false);
        move.setRidingRuntimeEntityId(0);
        move.setTeleportationCause(MovePlayerPacket.TeleportationCause.UNKNOWN);
        move.setEntityType(0);
        move.setTick(0);
        session.sendPacket(move);

        playerPosition = Vector3i.from(
                (int) Math.floor(position.x),
                (int) Math.floor(position.y),
                (int) Math.floor(position.z)
        );
        ownPositionSynced = true;
        updateEmptyChunks(playerPosition);
    }

    private boolean isOwnHytalePlayer(String playerName, UUID playerUuid) {
        if (uuid != null && uuid.equals(playerUuid)) {
            return true;
        }
        if (bedrockUsername == null) {
            return false;
        }
        return (config.getPlayerPrefix().replace(" ", "") + bedrockUsername).equals(playerName);
    }

    private void ensureRemotePlayerListEntry(RemotePlayerState player) {
        if (player.uuid == null || hytalePlayerUuids.containsValue(player.uuid)) {
            return;
        }
        PlayerListPacket packet = new PlayerListPacket();
        packet.setAction(PlayerListPacket.Action.ADD);
        PlayerListPacket.Entry entry = new PlayerListPacket.Entry(player.uuid);
        entry.setAction(PlayerListPacket.Action.ADD);
        entry.setName(player.name);
        entry.setXuid("");
        entry.setPlatformChatId("");
        entry.setBuildPlatform(BuildPlatform.UNKNOWN);
        entry.setSkin(createPlaceholderSkin(player.uuid));
        entry.setTeacher(false);
        entry.setHost(false);
        entry.setTrustedSkin(true);
        entry.setSubClient(false);
        entry.setColor(Color.WHITE);
        packet.getEntries().add(entry);
        session.sendPacket(packet);
    }

    private void removeRemotePlayer(int entityId) {
        RemotePlayerState player = remotePlayers.remove(entityId);
        if (player != null) {
            sendRemoveRemotePlayer(player);
        }
    }

    private void sendRemoveRemotePlayer(RemotePlayerState player) {
        if (!player.spawned) {
            return;
        }
        RemoveEntityPacket remove = new RemoveEntityPacket();
        remove.setUniqueEntityId(player.runtimeEntityId());
        session.sendPacket(remove);
        if (player.uuid != null && !hytalePlayerUuids.containsValue(player.uuid)) {
            PlayerListPacket listRemove = new PlayerListPacket();
            listRemove.setAction(PlayerListPacket.Action.REMOVE);
            PlayerListPacket.Entry entry = new PlayerListPacket.Entry(player.uuid);
            entry.setAction(PlayerListPacket.Action.REMOVE);
            listRemove.getEntries().add(entry);
            session.sendPacket(listRemove);
        }
        player.spawned = false;
    }

    private void sendPlayerListAdd(ServerPlayerListPlayer[] players) {
        if (players == null || players.length == 0) {
            return;
        }

        PlayerListPacket packet = new PlayerListPacket();
        packet.setAction(PlayerListPacket.Action.ADD);
        for (ServerPlayerListPlayer player : players) {
            if (player == null || player.uuid == null || player.username == null || player.username.isBlank()) {
                continue;
            }
            hytalePlayerUuids.put(player.username, player.uuid);

            PlayerListPacket.Entry entry = new PlayerListPacket.Entry(player.uuid);
            entry.setAction(PlayerListPacket.Action.ADD);
            entry.setName(player.username);
            entry.setXuid("");
            entry.setPlatformChatId("");
            entry.setBuildPlatform(BuildPlatform.UNKNOWN);
            entry.setSkin(createPlaceholderSkin(player.uuid));
            entry.setTeacher(false);
            entry.setHost(false);
            entry.setTrustedSkin(true);
            entry.setSubClient(false);
            entry.setColor(Color.WHITE);
            packet.getEntries().add(entry);
        }
        if (!packet.getEntries().isEmpty()) {
            session.sendPacket(packet);
        }
        for (RemotePlayerState player : remotePlayers.values()) {
            updateRemotePlayer(player);
        }
    }

    private void sendPlayerListRemove(UUID[] players) {
        if (players == null || players.length == 0) {
            return;
        }

        PlayerListPacket packet = new PlayerListPacket();
        packet.setAction(PlayerListPacket.Action.REMOVE);
        Set<UUID> removedPlayers = new HashSet<>();
        for (UUID playerId : players) {
            if (playerId == null) {
                continue;
            }
            removedPlayers.add(playerId);
            PlayerListPacket.Entry entry = new PlayerListPacket.Entry(playerId);
            entry.setAction(PlayerListPacket.Action.REMOVE);
            packet.getEntries().add(entry);
        }
        hytalePlayerUuids.values().removeIf(removedPlayers::contains);
        remotePlayers.values().removeIf(player -> {
            if (player.uuid != null && removedPlayers.contains(player.uuid)) {
                sendRemoveRemotePlayer(player);
                return true;
            }
            return false;
        });
        if (!packet.getEntries().isEmpty()) {
            session.sendPacket(packet);
        }
    }

    private static SerializedSkin createPlaceholderSkin(UUID playerId) {
        return SerializedSkin.builder()
                .skinId("hydustry-" + playerId)
                .playFabId("")
                .skinResourcePatch("{\"geometry\":{\"default\":\"geometry.humanoid.custom\"}}")
                .skinData(ImageData.of(64, 64, new byte[ImageData.DOUBLE_SKIN_SIZE]))
                .animations(List.of())
                .capeData(ImageData.EMPTY)
                .geometryData("{}")
                .geometryDataEngineVersion("0.0.0")
                .animationData("")
                .capeId("")
                .fullSkinId("hydustry-" + playerId)
                .armSize("wide")
                .color(Color.WHITE)
                .personaPieces(List.of())
                .tintColors(List.of())
                .trusted(true)
                .profileHash("")
                .build();
    }

    private void sendHytaleMessage(FormattedMessage formattedMessage) {
        String text = MessageUtil.formatMessageToPlainString(formattedMessage);
        if (text == null || text.isBlank()) {
            return;
        }
        if (formattedMessage != null
                && "server.chat.playerMessage".equals(formattedMessage.messageId)
                && !isBedrockPlayerMessage(text)) {
            text = config.getHytalePrefix() + " " + text;
        }

        TextPacket packet = new TextPacket();
        packet.setType(TextPacket.Type.SYSTEM);
        packet.setNeedsTranslation(false);
        packet.setSourceName("");
        packet.setMessage(text);
        packet.setParameters(List.of());
        packet.setXuid("");
        packet.setPlatformChatId("");
        packet.setFilteredMessage("");
        packet.setQueue(false);
        session.sendPacket(packet);
    }

    private boolean isBedrockPlayerMessage(String message) {
        String text = message.stripLeading();
        return onlineConnections.stream().anyMatch(connection -> {
            if (connection.bedrockUsername == null || connection.bedrockUsername.isBlank()) {
                return false;
            }
            String username = connection.config.getPlayerPrefix() + " " + connection.bedrockUsername;
            return !username.isBlank() && text.startsWith(username);
        });
    }

    private PacketSignal disconnect(String reason) {
        LOGGER.atInfo().log("Rejecting Bedrock session from " + session.getSocketAddress() + ": " + reason);
        session.disconnect(reason);
        return PacketSignal.HANDLED;
    }

    private record ChunkSectionPos(int x, int y, int z) {
    }

    private static final class RemotePlayerState {
        private final int entityId;
        private ModelTransform transform;
        private String name;
        private UUID uuid;
        private boolean isPlayer;
        private boolean spawned;

        private RemotePlayerState(int entityId) {
            this.entityId = entityId;
        }

        private long runtimeEntityId() {
            return Integer.toUnsignedLong(entityId) + 2;
        }
    }

    private enum Stage {
        NETWORK_SETTINGS,
        LOGIN,
        ENCRYPTION_HANDSHAKE,
        RESOURCE_PACKS,
        PLAY
    }

    private static VoxelShapesPacket cachedVoxelShapes;

    /**
     * The client resolves shape names (minecraft:empty, minecraft:unit_cube,
     * vanilla slab/stair shapes) against this registry, so it must carry the
     * vanilla shapes, not an empty map: an empty packet made every block
     * finalization fail with an invalid voxel shape handle. Data extracted
     * from a vanilla Bedrock Dedicated Server (protocol 2259), shipped as
     * /bedrock/voxel_shapes.json next to the block palette.
     */
    private static synchronized VoxelShapesPacket voxelShapesPacket() {
        if (cachedVoxelShapes != null) {
            return cachedVoxelShapes;
        }
        VoxelShapesPacket packet = new VoxelShapesPacket();
        try (java.io.InputStream input =
                     BedrockConnection.class.getResourceAsStream("/bedrock/voxel_shapes.json")) {
            if (input == null) {
                throw new java.io.IOException("Missing /bedrock/voxel_shapes.json resource");
            }
            com.google.gson.JsonObject root = com.google.gson.JsonParser
                    .parseString(new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8))
                    .getAsJsonObject();
            java.util.Map<String, Integer> nameMap = new HashMap<>();
            root.getAsJsonObject("nameMap").entrySet().forEach(entry ->
                    nameMap.put(entry.getKey(), entry.getValue().getAsInt()));
            java.util.List<SerializableVoxelShape> shapes = new ArrayList<>();
            for (com.google.gson.JsonElement element : root.getAsJsonArray("shapes")) {
                com.google.gson.JsonObject shape = element.getAsJsonObject();
                com.google.gson.JsonObject cells = shape.getAsJsonObject("cells");
                java.util.List<Short> storage = new ArrayList<>();
                cells.getAsJsonArray("storage").forEach(value -> storage.add(value.getAsShort()));
                shapes.add(new SerializableVoxelShape(
                        new SerializableVoxelShape.SerializableCells(
                                cells.get("xSize").getAsShort(),
                                cells.get("ySize").getAsShort(),
                                cells.get("zSize").getAsShort(),
                                storage),
                        floatList(shape.getAsJsonArray("x")),
                        floatList(shape.getAsJsonArray("y")),
                        floatList(shape.getAsJsonArray("z"))));
            }
            packet.setNameMap(nameMap);
            packet.setShapes(shapes);
            packet.setCustomShapeCount(0);
        } catch (Exception e) {
            // Fall back to the old empty packet rather than blocking join.
            packet.setNameMap(new HashMap<>());
            packet.setShapes(new ArrayList<>());
            packet.setCustomShapeCount(0);
        }
        cachedVoxelShapes = packet;
        return packet;
    }

    private static java.util.List<Float> floatList(com.google.gson.JsonArray array) {
        java.util.List<Float> values = new ArrayList<>();
        array.forEach(value -> values.add(value.getAsFloat()));
        return values;
    }
}
