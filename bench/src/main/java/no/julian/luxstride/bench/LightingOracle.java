package no.julian.luxstride.bench;

import com.google.gson.Gson;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.zip.GZIPOutputStream;
import net.minecraft.core.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.chunk.DataLayer;

/** Canonical v1 digests cover uncompressed bytes. Frames and state palettes are diagnostic sidecars. */
public final class LightingOracle {
    static final Comparator<ChunkPos> ORDER = Comparator.comparingInt(ChunkPos::x).thenComparingInt(ChunkPos::z);
    static final String[] NAMES = {"skyLightSha256", "blockLightSha256", "skySourcesSha256"};
    static final Gson JSON = new Gson();
    record Header(String dimension, boolean hasSkyLight, int min, int max, int chunkCount) {}
    record Column(int cx, int cz, List<String> frames, List<List<String>> records, String states) {}
    record Snapshot(Header header, String phase, List<Column> columns, Map<String,String> hashes) {}
    private interface Writer { void write(DataOutputStream out) throws IOException; }

    private static byte[] encode(Writer writer) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) { writer.write(out); }
        return bytes.toByteArray();
    }

    static MessageDigest sha() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    static String hex(byte[] digest) { return HexFormat.of().formatHex(digest); }
    static String hash(byte[] bytes) { return hex(sha().digest(bytes)); }

    private static void string(DataOutputStream out, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    static byte[] header(Header h, int stream) throws IOException {
        return encode(out -> {
            out.write("LuxStride".getBytes(StandardCharsets.US_ASCII));
            out.writeByte(0); out.writeByte(1); out.writeByte(stream);
            string(out,h.dimension);
            out.writeBoolean(h.hasSkyLight);
            out.writeInt(h.min); out.writeInt(h.max); out.writeInt(h.chunkCount);
        });
    }

    static byte[] section(int x,int z,int y,boolean correct,boolean enabled,int type,int tag,
                          byte[] raw,byte[] brightness) throws IOException {
        if (raw.length != 2048 || brightness.length != 2048) throw new IllegalArgumentException("section length");
        return encode(out -> {
            out.writeInt(x); out.writeInt(z); out.writeInt(y);
            out.writeBoolean(correct); out.writeBoolean(enabled); out.writeByte(type); out.writeByte(tag);
            out.write(raw); out.write(brightness);
        });
    }

    private static byte[] sources(int x,int z,int[] heights) throws IOException {
        return encode(out -> {
            out.writeInt(x); out.writeInt(z);
            for (int height : heights) out.writeInt(height);
        });
    }

    private static int nibble(int value) {
        if ((value & ~15) != 0) throw new IllegalStateException("Invalid light " + value);
        return value;
    }

    private static byte[] layer(ServerLevel level, LightLayer layer, int cx,int cz,int sy,
                                boolean correct,boolean enabled) throws IOException {
        var engine = level.getChunkSource().getLightEngine();
        var pos = SectionPos.of(cx,sy,cz);
        int type = switch (engine.getDebugSectionType(layer,pos)) {
            case EMPTY -> 0;
            case LIGHT_ONLY -> 1;
            case LIGHT_AND_DATA -> 2;
        };
        DataLayer data = engine.getLayerListener(layer).getDataLayerData(pos);
        int tag;
        byte[] raw = new byte[2048];
        if (data == null) tag = 0;
        else if (data.isEmpty()) tag = 1;
        else if (data.isDefinitelyHomogenous()) {
            tag = 2;
            int uniform = nibble(data.get(0,0,0));
            if (uniform == 0) throw new IllegalStateException("Unexpected lazy zero");
            Arrays.fill(raw, (byte)(uniform * 17));
        } else {
            tag = 3;
            raw = data.copy().getData();
        }
        byte[] brightness = new byte[2048];
        var cursor = new BlockPos.MutableBlockPos();
        for (int i = 0; i < 4096; i++) {
            cursor.set(cx*16+(i&15), sy*16+(i>>8), cz*16+((i>>4)&15));
            int value = nibble(level.getBrightness(layer,cursor));
            brightness[i>>1] |= (byte)(value << (4*(i&1)));
        }
        return section(cx,cz,sy,correct,enabled,type,tag,raw,brightness);
    }

    static String frame(Path root,byte[] data) throws IOException {
        String id = hash(data);
        Path path = root.resolve("frames").resolve(id + ".gz");
        if (!Files.exists(path)) {
            Files.createDirectories(path.getParent());
            try (var out = new GZIPOutputStream(Files.newOutputStream(path))) { out.write(data); }
        }
        return id;
    }

    private static <T extends Comparable<T>> String property(BlockState state, Property<T> p) {
        return p.getName() + "=" + p.getName(state.getValue(p));
    }

    static String stateName(BlockState state) {
        String name = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        var names = state.getProperties().stream().map(p -> property(state,p)).sorted().toList();
        return names.isEmpty() ? name : name + "[" + String.join(",", names) + "]";
    }

    private static byte[] palette(List<String> names, short[] values) throws IOException {
        return encode(out -> {
            out.writeInt(names.size());
            for (String name : names) string(out,name);
            for (short value : values) out.writeShort(value);
        });
    }

    private static byte[] states(ServerLevel level,int cx,int cz,int min,int max) throws IOException {
        var ids = new IdentityHashMap<BlockState,Integer>();
        var names = new ArrayList<String>();
        var values = new short[(max-min)*4096];
        var pos = new BlockPos.MutableBlockPos();
        for (int i=0; i<values.length; i++) {
            pos.set(cx*16+(i&15), min*16+(i>>8), cz*16+((i>>4)&15));
            BlockState state = level.getBlockState(pos);
            Integer id = ids.get(state);
            if (id == null) {
                id = names.size();
                if (id > 65535) throw new IllegalStateException("Palette overflow");
                ids.put(state,id); names.add(stateName(state));
            }
            values[i]=(short)(int)id;
        }
        return palette(names,values);
    }

    private static MessageDigest[] streams(Header h) throws IOException {
        MessageDigest[] digest = {sha(),sha(),sha()};
        for (int i=0; i<3; i++) digest[i].update(header(h,i+1));
        return digest;
    }

    private static Map<String,String> finish(MessageDigest[] digests) {
        var result = new LinkedHashMap<String,String>();
        for (int i=0; i<3; i++) result.put(NAMES[i],hex(digests[i].digest()));
        return result;
    }

    static Snapshot capture(ServerLevel level, String phase, Collection<ChunkPos> keys, Path root) throws IOException {
        var sorted = new TreeSet<>(ORDER);
        sorted.addAll(keys);
        if (sorted.size()!=keys.size() || sorted.isEmpty()) throw new IllegalArgumentException("Invalid footprint");
        var cache = level.getChunkSource();
        var engine = cache.getLightEngine();
        var h = new Header(level.dimension().identifier().toString(),level.dimensionType().hasSkyLight(),
                engine.getMinLightSection(),engine.getMaxLightSection(),sorted.size());
        var digests = streams(h);
        var columns = new ArrayList<Column>();
        for (var key : sorted) {
            int x=key.x(), z=key.z();
            var chunk = Objects.requireNonNull(cache.getChunkNow(x,z),"Unloaded " + key);
            boolean correct=chunk.isLightCorrect(), enabled=engine.lightOnInColumn(SectionPos.getZeroNode(x,z));
            if (!correct || !enabled) throw new IllegalStateException("Unready FULL column " + key);
            var frames = new ArrayList<String>();
            var indexes = new ArrayList<List<String>>();
            for (int i=0; i<2; i++) {
                var data = new ByteArrayOutputStream();
                var index = new ArrayList<String>();
                for (int y=h.min; y<h.max; y++) {
                    byte[] record = layer(level,i==0?LightLayer.SKY:LightLayer.BLOCK,x,z,y,correct,enabled);
                    index.add(hash(record)); data.write(record);
                }
                byte[] records = data.toByteArray();
                digests[i].update(records); frames.add(frame(root,records)); indexes.add(index);
            }
            int[] heights = new int[256];
            for (int i=0; i<256; i++) heights[i] = chunk.getSkyLightSources().getLowestSourceY(i&15,i>>4);
            byte[] record = sources(x,z,heights);
            digests[2].update(record); frames.add(frame(root,record)); indexes.add(List.of(hash(record)));
            columns.add(new Column(x,z,frames,indexes,frame(root,states(level,x,z,h.min,h.max))));
        }
        return new Snapshot(h,phase,columns,finish(digests));
    }

    public static void main(String[] args) throws Exception {
        var expected = List.of("c6fb962054d8edd8c8ccb0b883dfbf656a475cafa7f4a7469509bc5bb5602d57",
                "216dec8a5bad91d3e5418e132a428813670d301cd5aba34b9e24c0dd61d91b92",
                "bcfb82d8cdbeb7733c0c4b96e1e8f0c556a9f93961c8f4b99c7ff8b967f3fc4b");
        var h = new Header("minecraft:overworld",true,0,1,1);
        for (int variant=0; variant<(args.length==0?1:2); variant++) {
            var bright = new byte[2048]; Arrays.fill(bright,(byte)255);
            // High nibble of local (3,4,5), corresponding to world (-13,4,37).
            if (variant==1) bright[((4<<8)|(5<<4)|3)>>1] = (byte)0xef;
            int[] heights = new int[256]; Arrays.fill(heights,Integer.MIN_VALUE);
            var records = List.of(section(-1,2,0,true,true,1,0,new byte[2048],bright),
                    section(-1,2,0,true,true,1,1,new byte[2048],new byte[2048]),sources(-1,2,heights));
            var digests = streams(h);
            for (int i=0; i<3; i++) digests[i].update(records.get(i));
            var hashes = finish(digests);
            if (variant==0) {
                if (!List.copyOf(hashes.values()).equals(expected)) throw new AssertionError(hashes);
                System.out.println(hashes);
            }
            if (args.length>0) {
                Path root = Path.of(args[0],variant==0?"baseline":"changed");
                var frames = new ArrayList<String>();
                for (var record : records) frames.add(frame(root,record));
                var column = new Column(-1,2,frames,frames.stream().map(List::of).toList(),
                        frame(root,palette(List.of("minecraft:air"),new short[4096])));
                Files.writeString(root.resolve("vector.json"),JSON.toJson(new Snapshot(h,"vector",List.of(column),hashes)));
            }
        }
    }
}
