package Hytale.Modification.hydustryprotocol.network.bedrock;

import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

final class HytaleBlockSectionDecoder {
    private static final int BLOCK_COUNT = 32 * 32 * 32;

    private HytaleBlockSectionDecoder() {
    }

    record DecodedSection(int[] blocks, int[] rotations) {
    }

    static DecodedSection decode(byte[] data) throws IOException {
        if (data == null) {
            throw new IOException("Hytale SetChunk has no block data");
        }
        ByteBuffer input = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        PaletteResult blocks = readPalette(input, true);
        // SetChunk palettes are blocks, filler, rotation. Filler cells belong
        // to a multi-block model whose origin is elsewhere; rendering them
        // duplicates the whole model at every occupied cell, so mask them.
        PaletteResult filler = readPalette(input, true);
        PaletteResult rotation = readPalette(input, true);
        if (filler.values() != null) {
            int[] blockValues = blocks.values();
            int[] fillerValues = filler.values();
            for (int i = 0; i < blockValues.length; i++) {
                if (fillerValues[i] != 0) {
                    blockValues[i] = BlockType.EMPTY_ID;
                }
            }
        }
        if (input.hasRemaining()) {
            throw new IOException("Hytale SetChunk contains " + input.remaining() + " unexpected trailing byte(s)");
        }
        int[] rotations = rotation.values();
        if (rotations == null) {
            rotations = new int[BLOCK_COUNT];
        }
        // Rotation index = roll*16 + pitch*4 + yaw, each a quarter turn
        // (0=None, 1=90, 2=180, 3=270). Keep the full 0-63 index.
        for (int i = 0; i < rotations.length; i++) {
            rotations[i] &= 63;
        }
        // The rotation palette values run one cell behind the block
        // palette: the rotation stored at index i-1 belongs to the block
        // at index i (a stair took its +x neighbour's rotation until this
        // shift). Shift once here so every reader sees aligned data.
        int[] alignedRotations = new int[BLOCK_COUNT];
        System.arraycopy(rotations, 0, alignedRotations, 1, BLOCK_COUNT - 1);
        return new DecodedSection(blocks.values(), alignedRotations);
    }

    private static PaletteResult readPalette(ByteBuffer input, boolean readValues) throws IOException {
        requireRemaining(input, 1, "palette type");
        int type = Byte.toUnsignedInt(input.get());
        if (type == 0) {
            if (!readValues) {
                return new PaletteResult(null);
            }
            int[] values = new int[BLOCK_COUNT];
            java.util.Arrays.fill(values, BlockType.EMPTY_ID);
            return new PaletteResult(values);
        }

        int bitsPerIndex;
        int keyBytes;
        int entryBytes;
        switch (type) {
            case 1 -> {
                bitsPerIndex = 4;
                keyBytes = 1;
                entryBytes = 7;
            }
            case 2 -> {
                bitsPerIndex = 8;
                keyBytes = 1;
                entryBytes = 7;
            }
            case 3 -> {
                bitsPerIndex = 16;
                keyBytes = 2;
                entryBytes = 8;
            }
            default -> throw new IOException("Unknown Hytale block palette type " + type);
        }

        requireRemaining(input, Short.BYTES, "palette entry count");
        int entryCount = Short.toUnsignedInt(input.getShort());
        int maximumEntries = 1 << bitsPerIndex;
        if (entryCount == 0 || entryCount > maximumEntries) {
            throw new IOException("Invalid Hytale block palette entry count " + entryCount);
        }

        int[] internalToExternal = new int[maximumEntries];
        java.util.Arrays.fill(internalToExternal, Integer.MIN_VALUE);
        requireRemaining(input, Math.multiplyExact(entryCount, entryBytes), "palette entries");
        for (int i = 0; i < entryCount; i++) {
            int key = keyBytes == 1
                    ? Byte.toUnsignedInt(input.get())
                    : Short.toUnsignedInt(input.getShort());
            int externalId = input.getInt();
            input.getShort();
            if (internalToExternal[key] != Integer.MIN_VALUE) {
                throw new IOException("Duplicate internal ID in Hytale block palette: " + key);
            }
            internalToExternal[key] = externalId;
        }

        int valueBytes = bitsPerIndex == 4 ? BLOCK_COUNT / 2
                : bitsPerIndex == 8 ? BLOCK_COUNT
                : BLOCK_COUNT * Short.BYTES;
        requireRemaining(input, valueBytes, "palette block values");
        int[] values = readValues ? new int[BLOCK_COUNT] : null;
        for (int index = 0; index < BLOCK_COUNT; index++) {
            int internalId;
            if (bitsPerIndex == 4) {
                int packed = Byte.toUnsignedInt(input.get(input.position() + (index >>> 1)));
                internalId = (index & 1) == 0 ? packed & 0x0f : packed >>> 4;
            } else if (bitsPerIndex == 8) {
                internalId = Byte.toUnsignedInt(input.get(input.position() + index));
            } else {
                internalId = Short.toUnsignedInt(input.getShort(input.position() + index * Short.BYTES));
            }
            int externalId = internalToExternal[internalId];
            if (externalId == Integer.MIN_VALUE) {
                throw new IOException("Hytale block palette references an unknown internal ID " + internalId);
            }
            if (values != null) {
                values[index] = externalId;
            }
        }
        input.position(input.position() + valueBytes);
        return new PaletteResult(values);
    }

    private static void requireRemaining(ByteBuffer input, int length, String field) throws IOException {
        if (length < 0 || input.remaining() < length) {
            throw new IOException("Truncated Hytale block section while reading " + field);
        }
    }

    private record PaletteResult(int[] values) {
    }
}
