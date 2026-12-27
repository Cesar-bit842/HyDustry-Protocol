package Hytale.Modification.hydustryprotocol.network.bedrock;

import io.netty.channel.Channel;
import org.cloudburstmc.protocol.bedrock.BedrockPeer;
import org.cloudburstmc.protocol.bedrock.BedrockSessionFactory;

import javax.crypto.SecretKey;

final class NetherNetBedrockPeer extends BedrockPeer {
    private static final int EQUIVALENT_RAKNET_PROTOCOL = 11;

    NetherNetBedrockPeer(Channel channel, BedrockSessionFactory sessionFactory) {
        super(channel, sessionFactory);
    }

    @Override
    public void enableEncryption(SecretKey secretKey) {
        // WebRTC's DTLS already encrypts the data channel.
    }

    @Override
    public int getRakVersion() {
        return EQUIVALENT_RAKNET_PROTOCOL;
    }
}
