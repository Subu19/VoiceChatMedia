package io.github.subu19.voicechatmedia.video;

import org.bukkit.entity.Player;
import org.bukkit.map.MapView;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Optional;
import java.util.logging.Logger;

/**
 * Talks to Minecraft directly, past Bukkit, for three things Bukkit can't do (Paper 26.x names; Minecraft is no longer
 * obfuscated). If any of it is missing, {@link #AVAILABLE} is false and screens use Bukkit's renderers instead.
 * <ul>
 * <li>map packets with only a changed rectangle ({@code Player.sendMap} always sends all 128x128 pixels);</li>
 * <li>a map's stored pixels, written without marking them changed. Drawing through Bukkit marks them changed, and then
 * the server re-sends the map, a few times a second, to everyone who can see the frame;</li>
 * <li>how many bytes wait in a player's connection: map packets piling up there is lag, seen at once.</li>
 * </ul>
 */
final class MapPackets {
    private static final Logger LOG = Logger.getLogger("VoiceChatMedia");
    private static Method getHandle, send, unsafe, outboundBuffer, pendingBytes;
    private static Field listener, connection, channel, worldMap, colors;
    private static Constructor<?> packet, mapId, patch;
    static final boolean AVAILABLE = init();

    private MapPackets() {
    }

    private static boolean init() {
        try {
            ClassLoader loader = org.bukkit.Bukkit.getServer().getClass().getClassLoader();
            Class<?> mapIdClass = Class.forName("net.minecraft.world.level.saveddata.maps.MapId", false, loader);
            Class<?> patchClass = Class.forName("net.minecraft.world.level.saveddata.maps.MapItemSavedData$MapPatch", false, loader);
            Class<?> packetClass = Class.forName("net.minecraft.network.protocol.game.ClientboundMapItemDataPacket", false, loader);
            mapId = mapIdClass.getConstructor(int.class);
            patch = patchClass.getConstructor(int.class, int.class, int.class, int.class, byte[].class);
            packet = packetClass.getConstructor(mapIdClass, byte.class, boolean.class, Optional.class, Optional.class);
            Class<?> packetInterface = Class.forName("net.minecraft.network.protocol.Packet", false, loader);
            Class<?> serverPlayer = Class.forName("net.minecraft.server.level.ServerPlayer", false, loader);
            listener = serverPlayer.getField("connection");
            send = listener.getType().getMethod("send", packetInterface);
            connection = field(Class.forName("net.minecraft.server.network.ServerCommonPacketListenerImpl", false, loader), "connection");
            channel = field(connection.getType(), "channel");
            Class<?> nettyChannel = Class.forName("io.netty.channel.Channel", false, loader);
            unsafe = nettyChannel.getMethod("unsafe");
            outboundBuffer = unsafe.getReturnType().getMethod("outboundBuffer");
            pendingBytes = outboundBuffer.getReturnType().getMethod("totalPendingWriteBytes");
            Class<?> craftMapView = Class.forName("org.bukkit.craftbukkit.map.CraftMapView", false, loader);
            worldMap = field(craftMapView, "worldMap");
            colors = field(worldMap.getType(), "colors");
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LOG.warning("Screens can't send partial map updates on this server (" + e + "): sending whole maps through Bukkit,"
                    + " which needs more bandwidth");
            return false;
        }
    }

    private static Field field(Class<?> owner, String name) throws NoSuchFieldException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static Object handle(Player player) throws ReflectiveOperationException {
        if (getHandle == null) getHandle = player.getClass().getMethod("getHandle");
        return getHandle.invoke(player);
    }

    /** Sends the w x h rectangle at (x, y) of the map: pixels are its palette bytes, row by row. */
    static void send(Player player, int map, int x, int y, int w, int h, byte[] pixels) throws ReflectiveOperationException {
        Object data = packet.newInstance(mapId.newInstance(map), (byte) 0, true, Optional.empty(),
                Optional.of(patch.newInstance(x, y, w, h, pixels)));
        send.invoke(listener.get(handle(player)), data);
    }

    /** The map's stored pixels (128x128), which the server sends whole to a player who starts seeing the map. Write only on the main thread. */
    static byte[] colors(MapView view) throws ReflectiveOperationException {
        return (byte[]) colors.get(worldMap.get(view));
    }

    /** Bytes waiting to go out to the player, or -1 if unknown. */
    static long backlog(Player player) {
        try {
            Object nettyChannel = channel.get(connection.get(listener.get(handle(player))));
            if (nettyChannel == null) return -1;
            Object buffer = outboundBuffer.invoke(unsafe.invoke(nettyChannel));
            return buffer == null ? -1 : (long) pendingBytes.invoke(buffer);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return -1;
        }
    }
}
