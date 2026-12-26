package ing.prometheusreengineer.minecraft.dawn.fake;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.ssl.SslContext;
import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * api.dawn.gg on loopback: TLS and HTTP on one port, as the real host has REST and the websocket, with a new
 * {@link FakeHandler} for each connection.
 */
final class TlsServer implements AutoCloseable {
    static final int MAX_CONTENT = 32 * 1024 * 1024;

    private final EventLoopGroup boss = new NioEventLoopGroup(1);
    private final EventLoopGroup workers = new NioEventLoopGroup();
    private final Channel channel;

    private TlsServer(InetSocketAddress bind, SslContext ssl, Supplier<ChannelHandler> handlers)
            throws InterruptedException {
        channel = new ServerBootstrap()
                .group(boss, workers)
                .channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        ch.pipeline()
                                .addLast("tls", ssl.newHandler(ch.alloc()))
                                .addLast("http", new HttpServerCodec())
                                .addLast("aggregator", new HttpObjectAggregator(MAX_CONTENT))
                                .addLast("handler", handlers.get());
                    }
                })
                .bind(bind)
                .sync()
                .channel();
    }

    /** Listens on {@code bind}, everything answered by {@code backend}. */
    static TlsServer start(InetSocketAddress bind, SslContext ssl, FakeBackend backend) throws InterruptedException {
        AtomicInteger connections = new AtomicInteger();
        return new TlsServer(bind, ssl, () -> new FakeHandler(backend, connections));
    }

    int port() {
        return ((InetSocketAddress) channel.localAddress()).getPort();
    }

    @Override
    public void close() {
        channel.close().syncUninterruptibly();
        // No quiet period: the server is closed, so nothing new can arrive.
        boss.shutdownGracefully(0, 5, TimeUnit.SECONDS);
        workers.shutdownGracefully(0, 5, TimeUnit.SECONDS).syncUninterruptibly();
    }
}
