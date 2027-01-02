// Java's numbers are Linux's and the system is macOS: what android.system.Os, java.net and java.nio say must still be what they say on
// Android. Run with os_numbers.py. Every check prints only when it fails; the last line counts them.
import static android.system.OsConstants.*;

import android.system.*;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.concurrent.TimeUnit;

public class OsNumbersTest {
    static int checks, failures;
    static File folder;

    static void check(boolean ok, String what) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + what);
        }
    }

    static void equal(Object got, Object wanted, String what) {
        check(Objects.equals(got, wanted), what + ": got " + got + ", wanted " + wanted);
    }

    interface Call {
        void run() throws Exception;
    }

    static void errno(int wanted, String what, Call call) {
        try {
            call.run();
            check(false, what + ": no error, wanted " + errnoName(wanted));
        } catch (ErrnoException e) {
            check(e.errno == wanted, what + ": " + errnoName(e.errno) + " (" + e.errno + "), wanted " + errnoName(wanted));
        } catch (Exception e) {
            check(false, what + ": " + e);
        }
    }

    static void throwsA(Class<?> wanted, String what, Call call) {
        try {
            call.run();
            check(false, what + ": no exception, wanted " + wanted.getSimpleName());
        } catch (Exception e) {
            check(wanted.isInstance(e), what + ": " + e + ", wanted " + wanted.getSimpleName());
        }
    }

    static void part(String name, Call call) {
        try {
            call.run();
        } catch (Throwable e) {
            check(false, name + " stopped: " + e);
            e.printStackTrace(System.out);
        }
    }

    static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    static StructPollfd pollfd(FileDescriptor fd, int events) {
        StructPollfd p = new StructPollfd();
        p.fd = fd;
        p.events = (short) events;
        return p;
    }

    static int poll(FileDescriptor fd, int events, int milliseconds) throws ErrnoException {
        StructPollfd p = pollfd(fd, events);
        Os.poll(new StructPollfd[] {p}, milliseconds);
        return p.revents;
    }

    static String read(FileDescriptor fd) throws Exception {
        byte[] got = new byte[100];
        int n = Os.read(fd, got, 0, got.length);
        return new String(got, 0, n, StandardCharsets.UTF_8);
    }

    static void files() throws Exception {
        String f = folder + "/file", d = folder + "/dir", link = folder + "/link", loop = folder + "/loop";
        errno(ENOENT, "open of nothing", () -> Os.open(folder + "/nothing", O_RDONLY, 0));
        FileDescriptor fd = Os.open(f, O_CREAT | O_RDWR | O_EXCL, 0640);
        errno(EEXIST, "open O_EXCL", () -> Os.open(f, O_CREAT | O_EXCL, 0600));
        Os.write(fd, bytes("hello"), 0, 5);
        equal(Os.lseek(fd, 0, SEEK_END), 5L, "lseek");
        StructStat s = Os.stat(f);
        check(S_ISREG(s.st_mode) && (s.st_mode & 0777) == 0640 && s.st_size == 5, "stat of a file: " + s);
        Os.mkdir(d, 0700);
        check(S_ISDIR(Os.stat(d).st_mode), "stat of a folder");
        errno(EEXIST, "mkdir twice", () -> Os.mkdir(d, 0700));
        errno(ENOTDIR, "a file as a folder", () -> Os.stat(f + "/x"));
        errno(EISDIR, "a folder for writing", () -> Os.open(d, O_WRONLY, 0));
        Os.close(Os.open(d + "/in", O_CREAT, 0600));
        errno(ENOTEMPTY, "remove of a full folder", () -> Os.remove(d));
        Os.symlink(f, link);
        check(S_ISLNK(Os.lstat(link).st_mode) && S_ISREG(Os.stat(link).st_mode), "lstat and stat of a link");
        equal(Os.readlink(link), f, "readlink");
        errno(ELOOP, "O_NOFOLLOW on a link", () -> Os.open(link, O_RDONLY | O_NOFOLLOW, 0));
        Os.symlink(loop, loop);
        errno(ELOOP, "a link to itself", () -> Os.stat(loop));
        errno(ENAMETOOLONG, "a long name", () -> Os.stat(folder + "/" + "x".repeat(400)));
        errno(EINVAL, "readlink of a file", () -> Os.readlink(f));
        errno(EBADF, "read of a closed file", () -> {
            FileDescriptor closed = Os.open(f, O_RDONLY, 0);
            Os.close(closed);
            Os.read(closed, new byte[1], 0, 1);
        });
        errno(ENODATA, "a missing xattr", () -> Os.getxattr(f, "user.none"));
        Os.setxattr(f, "user.a", bytes("1"), XATTR_CREATE);
        errno(EEXIST, "XATTR_CREATE of one that is there", () -> Os.setxattr(f, "user.a", bytes("2"), XATTR_CREATE));
        Os.setxattr(f, "user.a", bytes("2"), XATTR_REPLACE);
        equal(new String(Os.getxattr(f, "user.a")), "2", "getxattr");
        check(Os.access(f, R_OK | W_OK), "access");

        equal(Os.strerror(ENOTEMPTY), "Directory not empty", "strerror ENOTEMPTY");
        equal(Os.strerror(ECONNREFUSED), "Connection refused", "strerror ECONNREFUSED");
        equal(errnoName(11), "EAGAIN", "errnoName");
        check(new ErrnoException("open", ELOOP).getMessage().contains("ELOOP"), "ErrnoException's message");

        Os.fcntlInt(fd, F_SETFD, FD_CLOEXEC);
        equal(Os.fcntlVoid(fd, F_GETFD), FD_CLOEXEC, "F_GETFD");
        Os.fcntlInt(fd, F_SETFL, O_APPEND | O_NONBLOCK);
        int flags = Os.fcntlVoid(fd, F_GETFL);
        equal(flags & (O_ACCMODE | O_APPEND | O_NONBLOCK), O_RDWR | O_APPEND | O_NONBLOCK, "F_GETFL");
        FileDescriptor copy = new FileDescriptor();
        copy.setInt$(Os.fcntlInt(fd, F_DUPFD_CLOEXEC, 100));
        check(copy.getInt$() >= 100 && Os.fcntlVoid(copy, F_GETFD) == FD_CLOEXEC, "F_DUPFD_CLOEXEC");
        Os.close(copy);

        long size = Os.sysconf(_SC_PAGESIZE);
        equal(size, 16384L, "sysconf(_SC_PAGESIZE)");
        check(Os.sysconf(_SC_NPROCESSORS_ONLN) > 0 && Os.sysconf(_SC_CLK_TCK) == 100 && Os.sysconf(_SC_OPEN_MAX) > 100, "sysconf");
        Os.ftruncate(fd, size);
        long at = Os.mmap(0, size, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
        libcore.io.Memory.pokeByte(at, (byte) 'J');
        Os.msync(at, size, MS_SYNC);
        Os.lseek(fd, 0, SEEK_SET);
        equal(read(fd).substring(0, 5), "Jello", "a shared mapping writes the file");
        Os.madvise(at, size, MADV_SEQUENTIAL);
        Os.munmap(at, size);
        long anonymous = Os.mmap(0, size * 2, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, new FileDescriptor(), 0);
        libcore.io.Memory.pokeByte(anonymous, (byte) 7);
        Os.madvise(anonymous, size, MADV_DONTNEED);
        equal(libcore.io.Memory.peekByte(anonymous), (byte) 0, "MADV_DONTNEED gives back zeros");
        Os.munmap(anonymous, size * 2);
        errno(EINVAL, "mmap of nothing", () -> Os.mmap(0, 0, PROT_READ, MAP_PRIVATE, fd, 0));
        Os.close(fd);

        FileDescriptor[] pipe = Os.pipe2(O_NONBLOCK | O_CLOEXEC);
        errno(EAGAIN, "read of an empty pipe", () -> Os.read(pipe[0], new byte[1], 0, 1));
        equal(poll(pipe[0], POLLIN, 20), 0, "poll of an empty pipe");
        equal(poll(pipe[1], POLLOUT | POLLWRNORM, 0), POLLOUT | POLLWRNORM, "poll to write");
        Os.write(pipe[1], bytes("abc"), 0, 3);
        equal(poll(pipe[0], POLLIN, 1000), POLLIN, "poll with data");
        equal(Os.ioctlInt(pipe[0], FIONREAD), 3, "FIONREAD");
        Os.close(pipe[1]);
        check((poll(pipe[0], POLLIN, 1000) & POLLHUP) != 0, "POLLHUP");
        Os.close(pipe[0]);
    }

    static void tcp(int domain, String host) throws Exception {
        String t = host + " tcp ";
        InetAddress local = InetAddress.getByName(host);
        FileDescriptor server = Os.socket(domain, SOCK_STREAM, IPPROTO_TCP);
        Os.setsockoptInt(server, SOL_SOCKET, SO_REUSEADDR, 1);
        check(Os.getsockoptInt(server, SOL_SOCKET, SO_REUSEADDR) != 0, t + "SO_REUSEADDR");
        equal(Os.getsockoptInt(server, SOL_SOCKET, SO_TYPE), SOCK_STREAM, t + "SO_TYPE");
        equal(Os.getsockoptInt(server, SOL_SOCKET, SO_DOMAIN), domain, t + "SO_DOMAIN");
        equal(Os.getsockoptInt(server, SOL_SOCKET, SO_PROTOCOL), IPPROTO_TCP, t + "SO_PROTOCOL");
        Os.bind(server, local, 0);
        Os.listen(server, 5);
        InetSocketAddress bound = (InetSocketAddress) Os.getsockname(server);
        equal(bound.getAddress(), local, t + "getsockname");
        int port = bound.getPort();
        FileDescriptor again = Os.socket(domain, SOCK_STREAM, 0);
        errno(EADDRINUSE, t + "bind twice", () -> Os.bind(again, local, port));
        Os.close(again);

        Os.fcntlInt(server, F_SETFL, O_NONBLOCK);
        errno(EAGAIN, t + "accept of nobody", () -> Os.accept(server, null));
        FileDescriptor client = Os.socket(domain, SOCK_STREAM | SOCK_NONBLOCK, 0);
        check((Os.fcntlVoid(client, F_GETFL) & O_NONBLOCK) != 0, t + "SOCK_NONBLOCK");
        try {
            Os.connect(client, local, port);
        } catch (ErrnoException e) {
            equal(e.errno, EINPROGRESS, t + "connect that does not block");
        }
        check((poll(client, POLLOUT, 2000) & POLLOUT) != 0, t + "poll of a connect");
        equal(Os.getsockoptInt(client, SOL_SOCKET, SO_ERROR), 0, t + "SO_ERROR");
        InetSocketAddress peer = new InetSocketAddress(0);
        FileDescriptor got = Os.accept(server, peer);
        equal(peer.getAddress(), local, t + "accept's peer");
        equal(((InetSocketAddress) Os.getpeername(client)).getPort(), port, t + "getpeername");
        errno(EISCONN, t + "connect twice", () -> Os.connect(client, local, port));
        errno(EAGAIN, t + "recv of nothing", () -> Os.recvfrom(client, new byte[1], 0, 1, 0, null));
        Os.setsockoptTimeval(got, SOL_SOCKET, SO_RCVTIMEO, StructTimeval.fromMillis(30));
        equal(Os.getsockoptTimeval(got, SOL_SOCKET, SO_RCVTIMEO).toMillis(), 30L, t + "SO_RCVTIMEO");
        errno(EAGAIN, t + "recv that times out", () -> Os.recvfrom(got, new byte[1], 0, 1, 0, null));
        Os.sendto(client, bytes("peek"), 0, 4, 0, null, 0);
        byte[] seen = new byte[4];
        check(Os.recvfrom(got, seen, 0, 4, MSG_PEEK, null) == 4 && Os.recvfrom(got, seen, 0, 4, MSG_WAITALL, null) == 4, t + "MSG_PEEK");

        Os.setsockoptInt(client, IPPROTO_TCP, TCP_NODELAY, 1);
        check(Os.getsockoptInt(client, IPPROTO_TCP, TCP_NODELAY) != 0, t + "TCP_NODELAY");
        Os.setsockoptInt(client, SOL_SOCKET, SO_KEEPALIVE, 1);
        check(Os.getsockoptInt(client, SOL_SOCKET, SO_KEEPALIVE) != 0, t + "SO_KEEPALIVE");
        Os.setsockoptInt(client, SOL_SOCKET, SO_SNDBUF, 65536);
        check(Os.getsockoptInt(client, SOL_SOCKET, SO_SNDBUF) >= 65536, t + "SO_SNDBUF");
        Os.setsockoptLinger(client, SOL_SOCKET, SO_LINGER, new StructLinger(1, 7));
        StructLinger linger = Os.getsockoptLinger(client, SOL_SOCKET, SO_LINGER);
        check(linger.l_onoff != 0 && linger.l_linger == 7, t + "SO_LINGER in seconds: " + linger);
        if (domain == AF_INET) {
            Os.setsockoptInt(client, IPPROTO_IP, IP_TTL, 33);
            equal(Os.getsockoptInt(client, IPPROTO_IP, IP_TTL), 33, t + "IP_TTL");
        } else {
            equal(Os.getsockoptInt(client, IPPROTO_IPV6, IPV6_V6ONLY), 0, t + "IPV6_V6ONLY");
        }
        errno(ENOPROTOOPT, t + "an unknown option", () -> Os.getsockoptInt(client, SOL_SOCKET, 999));
        Os.shutdown(client, SHUT_WR);
        equal(Os.read(got, seen, 0, 4), 0, t + "end after shutdown");
        Os.close(got);
        Os.close(client);
        Os.close(server);
        FileDescriptor late = Os.socket(domain, SOCK_STREAM, 0);
        errno(ECONNREFUSED, t + "connect to a closed port", () -> Os.connect(late, local, port));
        Os.close(late);
    }

    static void udp(int domain, String host) throws Exception {
        String t = host + " udp ";
        InetAddress local = InetAddress.getByName(host);
        FileDescriptor a = Os.socket(domain, SOCK_DGRAM, IPPROTO_UDP), b = Os.socket(domain, SOCK_DGRAM, 0);
        Os.bind(a, local, 0);
        Os.bind(b, local, 0);
        int portA = ((InetSocketAddress) Os.getsockname(a)).getPort(), portB = ((InetSocketAddress) Os.getsockname(b)).getPort();
        equal(Os.sendto(a, bytes("hi"), 0, 2, 0, local, portB), 2, t + "sendto");
        check(poll(b, POLLIN, 2000) == POLLIN, t + "poll");
        InetSocketAddress from = new InetSocketAddress(0);
        byte[] got = new byte[10];
        equal(Os.recvfrom(b, got, 0, 10, 0, from), 2, t + "recvfrom");
        equal(from, new InetSocketAddress(local, portA), t + "sender");
        Os.connect(a, local, portB);
        Os.write(a, bytes("x"), 0, 1);
        equal(read(b), "x", t + "connected");
        Os.connect(a, unspecified(), 0);
        errno(ENOTCONN, t + "disconnected", () -> Os.getpeername(a));
        Os.close(a);
        Os.close(b);
    }

    /** The address that ends a datagram socket's connection, as PlainDatagramSocketImpl makes it. */
    static InetAddress unspecified() throws Exception {
        InetAddress address = InetAddress.getByAddress(new byte[4]);
        java.lang.reflect.Field holder = InetAddress.class.getDeclaredField("holder");
        holder.setAccessible(true);
        Object held = holder.get(address);
        java.lang.reflect.Field family = held.getClass().getDeclaredField("family");
        family.setAccessible(true);
        family.setInt(held, AF_UNSPEC);
        return address;
    }

    static void unix(String name, boolean isAbstract) throws Exception {
        String t = (isAbstract ? "abstract " : "unix ");
        UnixSocketAddress address = isAbstract ? UnixSocketAddress.createAbstract(name) : UnixSocketAddress.createFileSystem(name);
        FileDescriptor nobody = Os.socket(AF_UNIX, SOCK_STREAM, 0);
        errno(isAbstract ? ECONNREFUSED : ENOENT, t + "connect before bind", () -> Os.connect(nobody, address));
        Os.close(nobody);
        for (int round = 0; round < 2; round++) {  // the second finds what the first left behind
            if (round == 1 && !isAbstract) {
                Os.remove(name);
            }
            FileDescriptor server = Os.socket(AF_UNIX, SOCK_STREAM, 0), client = Os.socket(AF_UNIX, SOCK_STREAM, 0);
            Os.bind(server, address);
            Os.listen(server, 1);
            equal(Os.getsockname(server).toString(), address.toString(), t + "getsockname");
            FileDescriptor second = Os.socket(AF_UNIX, SOCK_STREAM, 0);
            errno(EADDRINUSE, t + "bind twice", () -> Os.bind(second, address));
            Os.close(second);
            Os.connect(client, address);
            UnixSocketAddress peer = UnixSocketAddress.createUnnamed();
            FileDescriptor got = Os.accept(server, peer);
            equal(peer.toString(), UnixSocketAddress.createUnnamed().toString(), t + "a client without a name");
            equal(Os.getpeername(client).toString(), address.toString(), t + "getpeername");
            Os.write(client, bytes("over"), 0, 4);
            equal(read(got), "over", t + "data");
            StructUcred credentials = Os.getsockoptUcred(got, SOL_SOCKET, SO_PEERCRED);
            check(credentials.pid == Os.getpid() && credentials.uid == Os.getuid(), t + "SO_PEERCRED: " + credentials);
            equal(Os.getsockoptInt(got, SOL_SOCKET, SO_DOMAIN), AF_UNIX, t + "SO_DOMAIN");
            Os.close(got);
            Os.close(client);
            Os.close(server);
        }
        FileDescriptor[] pair = {new FileDescriptor(), new FileDescriptor()};
        Os.socketpair(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0, pair[0], pair[1]);
        Os.write(pair[0], bytes("p"), 0, 1);
        equal(read(pair[1]), "p", "socketpair");
        Os.close(pair[0]);
        errno(EPIPE, "write to a closed pair", () -> Os.write(pair[1], bytes("p"), 0, 1));
        Os.close(pair[1]);
    }

    static void processes() throws Exception {
        equal(Os.strsignal(SIGUSR1).startsWith("User defined signal 1"), true, "strsignal(SIGUSR1)");
        errno(EINVAL, "kill with a signal macOS has not", () -> Os.kill(Os.getpid(), SIGPWR));
        Os.kill(Os.getpid(), 0);
        for (int signal : new int[] {SIGKILL, SIGUSR2, SIGBUS, SIGTERM}  /* (the runtime's children begin with SIGUSR1 blocked) */) {
            java.lang.Process child = new ProcessBuilder("/bin/sleep", "30").start();
            java.lang.reflect.Field f = child.getClass().getDeclaredField("pid");
            f.setAccessible(true);
            Os.kill((Integer) f.get(child), signal);
            check(child.waitFor(10, TimeUnit.SECONDS), "a process killed with " + signal + " ends");
            equal(child.exitValue(), 128 + signal, "exit value after signal " + signal);
        }
        equal(Os.uname().sysname, "Linux", "uname");
    }

    static void javaNet(String host) throws Exception {
        String t = host + " java.net ";
        InetAddress local = InetAddress.getByName(host);
        ServerSocket server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(local, 0));
        int port = server.getLocalPort();
        server.setSoTimeout(50);
        throwsA(SocketTimeoutException.class, t + "accept that times out", server::accept);
        server.setSoTimeout(5000);
        throwsA(BindException.class, t + "bind twice", () -> new ServerSocket().bind(new InetSocketAddress(local, port)));
        Socket client = new Socket();
        client.connect(new InetSocketAddress(local, port), 2000);
        Socket got = server.accept();
        client.setTcpNoDelay(true);
        client.setKeepAlive(true);
        client.setSoLinger(true, 3);
        client.setOOBInline(true);
        client.setReceiveBufferSize(40000);
        client.setTrafficClass(0x10);
        check(client.getTcpNoDelay() && client.getKeepAlive() && client.getSoLinger() == 3 && client.getOOBInline()
                && client.getReceiveBufferSize() >= 40000 && client.getReuseAddress() == false, t + "socket options");
        client.setSoTimeout(30);
        equal(client.getSoTimeout(), 30, t + "SoTimeout");
        throwsA(SocketTimeoutException.class, t + "read that times out", () -> client.getInputStream().read());
        got.getOutputStream().write(bytes("yes"));
        equal(client.getInputStream().available() >= 0, true, t + "available");
        equal(new String(client.getInputStream().readNBytes(3)), "yes", t + "data");
        got.close();
        equal(client.getInputStream().read(), -1, t + "end");
        client.close();
        server.close();
        throwsA(ConnectException.class, t + "connect to a closed port", () -> new Socket(local, port));

        DatagramSocket a = new DatagramSocket(0, local), b = new DatagramSocket(0, local);
        b.setSoTimeout(30);
        throwsA(SocketTimeoutException.class, t + "receive that times out", () -> b.receive(new DatagramPacket(new byte[9], 9)));
        b.setSoTimeout(3000);
        a.send(new DatagramPacket(bytes("dg"), 2, local, b.getLocalPort()));
        DatagramPacket packet = new DatagramPacket(new byte[9], 9);
        b.receive(packet);
        check(packet.getLength() == 2 && packet.getPort() == a.getLocalPort() && packet.getAddress().equals(local), t + "datagram");
        a.connect(local, b.getLocalPort());
        a.disconnect();
        a.setBroadcast(true);
        check(a.getBroadcast(), t + "SO_BROADCAST");
        a.close();
        b.close();
    }

    static SelectionKey await(Selector selector, int ops, String what) throws Exception {
        for (int i = 0; i < 50; i++) {
            selector.select(100);
            for (Iterator<SelectionKey> keys = selector.selectedKeys().iterator(); keys.hasNext(); ) {
                SelectionKey key = keys.next();
                keys.remove();
                if ((key.readyOps() & ops) != 0) {
                    return key;
                }
            }
        }
        check(false, what + ": never ready");
        return null;
    }

    static void channels(String host) throws Exception {
        String t = host + " nio ";
        InetAddress local = InetAddress.getByName(host);
        Selector selector = Selector.open();
        ServerSocketChannel server = ServerSocketChannel.open();
        server.setOption(StandardSocketOptions.SO_REUSEADDR, true);
        server.bind(new InetSocketAddress(local, 0));
        server.configureBlocking(false);
        equal(server.accept(), null, t + "accept of nobody");
        server.register(selector, SelectionKey.OP_ACCEPT);
        equal(selector.selectNow(), 0, t + "selectNow of nothing");
        SocketChannel client = SocketChannel.open();
        client.configureBlocking(false);
        client.setOption(StandardSocketOptions.TCP_NODELAY, true);
        client.setOption(StandardSocketOptions.SO_KEEPALIVE, true);
        client.setOption(StandardSocketOptions.SO_LINGER, 4);
        client.setOption(StandardSocketOptions.SO_SNDBUF, 50000);
        check(client.getOption(StandardSocketOptions.TCP_NODELAY) && client.getOption(StandardSocketOptions.SO_KEEPALIVE)
                && client.getOption(StandardSocketOptions.SO_LINGER) == 4 && client.getOption(StandardSocketOptions.SO_SNDBUF) >= 50000, t + "options");
        client.setOption(StandardSocketOptions.IP_TOS, 0x10);
        client.connect(server.getLocalAddress());
        SelectionKey connecting = client.register(selector, SelectionKey.OP_CONNECT);
        SocketChannel got = null;
        boolean connected = false;
        for (int i = 0; i < 50 && (got == null || !connected); i++) {
            selector.select(100);
            for (SelectionKey key : selector.selectedKeys()) {
                if (key.isValid() && key.isAcceptable()) got = server.accept();
                if (key.isValid() && key.isConnectable()) {
                    connected = client.finishConnect();
                    key.interestOps(0);
                }
            }
            selector.selectedKeys().clear();
        }
        check(got != null && connected, t + "accept and connect through a Selector");
        got.configureBlocking(false);
        equal(got.read(ByteBuffer.allocate(8)), 0, t + "read of nothing");
        SelectionKey reading = got.register(selector, SelectionKey.OP_READ);
        client.write(ByteBuffer.wrap(bytes("nio")));
        equal(await(selector, SelectionKey.OP_READ, t + "read"), reading, t + "the key that reads");
        ByteBuffer buffer = ByteBuffer.allocate(8);
        equal(got.read(buffer), 3, t + "read");
        connecting.interestOps(SelectionKey.OP_WRITE);
        equal(await(selector, SelectionKey.OP_WRITE, t + "write"), connecting, t + "the key that writes");
        connecting.cancel();
        Selector sleeping = Selector.open();
        new Thread(() -> {
            try { Thread.sleep(50); } catch (InterruptedException ignored) {}
            sleeping.wakeup();
        }).start();
        long before = System.nanoTime();
        sleeping.select(5000);
        check(System.nanoTime() - before < 3_000_000_000L, t + "wakeup");
        sleeping.close();
        client.close();
        await(selector, SelectionKey.OP_READ, t + "end");
        equal(got.read(ByteBuffer.allocate(8)), -1, t + "end");
        got.close();
        SocketAddress gone = server.getLocalAddress();
        server.close();
        throwsA(ConnectException.class, t + "connect to a closed port", () -> SocketChannel.open(gone));

        DatagramChannel a = DatagramChannel.open(), b = DatagramChannel.open();
        a.bind(new InetSocketAddress(local, 0));
        b.bind(new InetSocketAddress(local, 0));
        b.configureBlocking(false);
        b.register(selector, SelectionKey.OP_READ);
        a.send(ByteBuffer.wrap(bytes("dc")), b.getLocalAddress());
        await(selector, SelectionKey.OP_READ, t + "datagram");
        equal(b.receive(ByteBuffer.allocate(8)), a.getLocalAddress(), t + "datagram's sender");
        a.close();
        b.close();
        selector.close();
    }

    static void nioFiles() throws Exception {
        Path base = folder.toPath().resolve("nio");
        Files.createDirectory(base);
        Path f = base.resolve("f"), d = base.resolve("d"), link = base.resolve("l");
        throwsA(NoSuchFileException.class, "Files of nothing", () -> Files.size(f));
        Files.write(f, bytes("0123456789"));
        throwsA(FileAlreadyExistsException.class, "createFile twice", () -> Files.createFile(f));
        Files.createDirectory(d);
        Files.createFile(d.resolve("x"));
        throwsA(DirectoryNotEmptyException.class, "delete of a full folder", () -> Files.delete(d));
        throwsA(NotDirectoryException.class, "a listing of a file", () -> Files.newDirectoryStream(f));
        Files.createSymbolicLink(link, f);
        check(Files.isSymbolicLink(link) && Files.size(link) == 10, "a link");
        throwsA(IOException.class, "NOFOLLOW_LINKS", () -> Files.newByteChannel(link, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
        Files.setPosixFilePermissions(f, PosixFilePermissions.fromString("rw-r-----"));
        equal(PosixFilePermissions.toString(Files.getPosixFilePermissions(f)), "rw-r-----", "permissions");
        Files.move(f, base.resolve("g"), StandardCopyOption.ATOMIC_MOVE);
        Files.copy(base.resolve("g"), f);
        try (FileChannel c = FileChannel.open(f, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            MappedByteBuffer map = c.map(FileChannel.MapMode.READ_WRITE, 3, 4);
            equal((char) map.get(0), '3', "FileChannel.map");
            map.put(0, (byte) 'x');
            map.force();
            try (FileLock lock = c.lock()) {
                check(lock.isValid(), "FileChannel.lock");
            }
        }
        equal(Files.readString(f), "012x456789", "what the mapping wrote");
        java.nio.channels.Pipe pipe = java.nio.channels.Pipe.open();
        pipe.sink().write(ByteBuffer.wrap(bytes("pipe")));
        equal(pipe.source().read(ByteBuffer.allocate(8)), 4, "Pipe");
    }

    public static void main(String[] args) throws Exception {
        folder = new File(args[0]);
        part("files", OsNumbersTest::files);
        part("tcp4", () -> tcp(AF_INET, "127.0.0.1"));
        part("tcp6", () -> tcp(AF_INET6, "::1"));
        part("udp4", () -> udp(AF_INET, "127.0.0.1"));
        part("udp6", () -> udp(AF_INET6, "::1"));
        part("unix", () -> unix(folder + "/s", false));
        part("abstract", () -> unix("capdroid.test." + Os.getpid() + "." + "n".repeat(40), true));
        part("processes", OsNumbersTest::processes);
        part("java.net 4", () -> javaNet("127.0.0.1"));
        part("java.net 6", () -> javaNet("::1"));
        part("nio 4", () -> channels("127.0.0.1"));
        part("nio 6", () -> channels("::1"));
        part("nio files", OsNumbersTest::nioFiles);
        System.out.println((failures == 0 ? "PASS " : "FAILED ") + (checks - failures) + " of " + checks);
        System.exit(failures == 0 ? 0 : 1);
    }
}
