package Hytale.Modification.hydustryprotocol.network.bedrock;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.MessageToMessageCodec;
import org.cloudburstmc.protocol.bedrock.netty.BedrockBatchWrapper;

import java.util.List;

@ChannelHandler.Sharable
final class NetherNetFrameCodec extends MessageToMessageCodec<ByteBuf, BedrockBatchWrapper> {
    static final String NAME = "hydustry-nethernet-frame-codec";
    static final NetherNetFrameCodec INSTANCE = new NetherNetFrameCodec();

    private NetherNetFrameCodec() {
    }

    @Override
    protected void encode(ChannelHandlerContext context, BedrockBatchWrapper batch, List<Object> output) {
        if (batch.getCompressed() == null) {
            throw new IllegalStateException("Bedrock batch has not been compressed");
        }
        output.add(batch.getCompressed().retainedSlice());
    }

    @Override
    protected void decode(ChannelHandlerContext context, ByteBuf message, List<Object> output) {
        if (message.isReadable()) {
            output.add(BedrockBatchWrapper.newInstance(message.readRetainedSlice(message.readableBytes()), null));
        }
    }
}
