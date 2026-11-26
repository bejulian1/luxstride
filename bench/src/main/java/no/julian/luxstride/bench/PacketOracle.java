package no.julian.luxstride.bench;

import io.netty.buffer.Unpooled;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.*;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.*;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.*;
import no.julian.luxstride.bench.mixin.EngineAccess;

/** Exercise the actual server packet codec and queued storage on the light owner. */
final class PacketOracle {
    static void verify(ServerLevel level, BlockPos pos) {
        var engine=level.getChunkSource().getLightEngine();
        var key=ChunkPos.containing(pos);
        var owner=((EngineAccess)engine).bench$executor();
        // The fixture fences this dimension before entry. No game tick runs during this task.
        CompletableFuture.runAsync(() -> {
            int count=engine.getLightSectionCount();
            BitSet sparse=new BitSet(); sparse.set(0); sparse.set(count-1);
            roundTrip(new ClientboundLightUpdatePacketData(key,engine,null,null),count);
            roundTrip(new ClientboundLightUpdatePacketData(key,engine,sparse,sparse),count);
            var empty=new BitSet();
            var omitted=new ClientboundLightUpdatePacketData(key,engine,empty,empty);
            roundTrip(omitted,count);
            if (!omitted.blockYMask().isEmpty() || !omitted.skyYMask().isEmpty()
                    || !omitted.emptyBlockYMask().isEmpty() || !omitted.emptySkyYMask().isEmpty())
                throw new AssertionError("Empty section selection");
            var storage=(LightEngine<?,?>)engine.getLayerListener(LightLayer.BLOCK);
            var section=SectionPos.of(pos);
            int bit=section.y()-engine.getMinLightSection();
            BitSet select=new BitSet(); select.set(bit);
            byte[] pattern=new byte[2048]; Arrays.fill(pattern,(byte)0x3e);
            DataLayer original=storage.getDataLayerData(section);
            var neighbor=SectionPos.of(key.x(),section.y()+1,key.z());
            var next=storage.getDataLayerData(neighbor);
            try {
                for (var sample:List.of(new DataLayer(),new DataLayer(15),new DataLayer(new byte[2048]),new DataLayer(pattern))) {
                    var expected=sample.copy().getData();
                    storage.queueSectionData(section.asLong(),new DataLayer(7));
                    storage.queueSectionData(section.asLong(),sample);
                    storage.queueSectionData(neighbor.asLong(),new DataLayer(4));
                    if (storage.getDataLayerData(section)!=sample || storage.getDataLayerData(neighbor).get(0,0,0)!=4)
                        throw new AssertionError("Queued replacement");
                    var packet=new ClientboundLightUpdatePacketData(key,engine,empty,select);
                    boolean lazyZero=sample.isEmpty();
                    if (packet.emptyBlockYMask().get(bit)!=lazyZero || packet.blockYMask().get(bit)==lazyZero)
                        throw new AssertionError("Storage form mask");
                    var independent=sample.copy();
                    sample.set(0,0,0,(sample.get(0,0,0)+1)&15);
                    independent.set(1,0,0,(independent.get(1,0,0)+1)&15);
                    if (independent.get(0,0,0)==sample.get(0,0,0) || independent.get(1,0,0)==sample.get(1,0,0))
                        throw new AssertionError("Aliased copy");
                    if (!lazyZero && !Arrays.equals(expected,packet.blockUpdates().getFirst()))
                        throw new AssertionError("Packet retained producer-owned bytes");
                    roundTrip(packet,count);
                    storage.queueSectionData(section.asLong(),null);
                    if (storage.getDataLayerData(section)!=original) throw new AssertionError("Queue cancellation");
                }
            } finally {
                storage.queueSectionData(section.asLong(),null);
                storage.queueSectionData(neighbor.asLong(),null);
                if (storage.getDataLayerData(neighbor)!=next) throw new AssertionError("Neighbor cancellation");
            }
        },owner::schedule).orTimeout(60,java.util.concurrent.TimeUnit.SECONDS).join();
    }

    private static void masks(BitSet data,BitSet empty,List<byte[]> updates,int count) {
        if (data.intersects(empty) || Math.max(data.length(),empty.length())>count || data.cardinality()!=updates.size()
                || updates.stream().anyMatch(a->a.length!=2048)) throw new AssertionError("Invalid light packet layout");
    }
    private static void roundTrip(ClientboundLightUpdatePacketData packet,int count) {
        masks(packet.skyYMask(),packet.emptySkyYMask(),packet.skyUpdates(),count);
        masks(packet.blockYMask(),packet.emptyBlockYMask(),packet.blockUpdates(),count);
        var buf=Unpooled.buffer();
        try {
            ClientboundLightUpdatePacketData.STREAM_CODEC.encode(buf,packet);
            var copy=ClientboundLightUpdatePacketData.STREAM_CODEC.decode(buf);
            if (buf.isReadable() || !copy.skyYMask().equals(packet.skyYMask()) || !copy.blockYMask().equals(packet.blockYMask())
                    || !copy.emptySkyYMask().equals(packet.emptySkyYMask()) || !copy.emptyBlockYMask().equals(packet.emptyBlockYMask())
                    || !Arrays.deepEquals(copy.skyUpdates().toArray(),packet.skyUpdates().toArray())
                    || !Arrays.deepEquals(copy.blockUpdates().toArray(),packet.blockUpdates().toArray()))
                throw new AssertionError("Light packet round trip");
        } finally { buf.release(); }
    }
}
