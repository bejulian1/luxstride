package no.julian.luxstride.bench;

import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.LevelChunk;

/** A remote nine-column sample isolated from the forced tickets around the gallery. */
public final class ReloadProbe {
    private static ReloadProbe waiting;
    final List<ChunkPos> targets=LightBenchFixture.grid(256,258);
    private final SortedSet<ChunkPos> pins=LightBenchFixture.ring(targets,1);
    private final Set<ChunkPos> unloaded=new HashSet<>();
    private final LightBenchFixture fixture;
    private final BlockPos source=new BlockPos(257*16-1,96,257*16);
    private int beforeSky, beforeBlock;

    ReloadProbe(LightBenchFixture fixture) { this.fixture=fixture; }

    public static void unloaded(ServerLevel level,LevelChunk chunk) {
        if (waiting!=null && level==waiting.fixture.level && waiting.pins.contains(chunk.getPos()))
            waiting.unloaded.add(chunk.getPos());
    }

    void action(String phase) {
        var level=fixture.level;
        var receiver=source.east();
        switch (phase) {
            case "reload-before" -> {
                fixture.pin(pins);
                // Give each bottom padding section real skylight to persist. A
                // completely dark section may reload as either lazy or allocated zero.
                int bottom=level.getMinY();
                for (var p:targets) {
                    int x=p.getMinBlockX()+8, z=p.getMinBlockZ()+8;
                    fixture.fill(x,bottom,z,x,bottom+3,z,"air");
                }
                fixture.put(source,fixture.state("glowstone"),LightBenchFixture.PRESERVE);
                fixture.fence(phase);
                beforeSky=level.getBrightness(LightLayer.SKY,receiver);
                beforeBlock=level.getBrightness(LightLayer.BLOCK,receiver);
                if (beforeBlock!=14) throw new IllegalStateException("Remote seam source failed");
            }
            case "reload-release" -> {
                level.getServer().saveEverything(true,true,true);
                waiting=this;
                for (var p : pins) level.setChunkForced(p.x(),p.z(),false);
                fixture.pins.removeAll(pins);
            }
            case "reload-after" -> {
                if (!unloaded.containsAll(targets) || targets.stream().anyMatch(
                        p -> level.getChunkSource().getChunkNow(p.x(),p.z())!=null))
                    throw new IllegalStateException("Remote group did not unload: "+unloaded);
                waiting=null;
                fixture.pin(pins);
                fixture.fence(phase);
                if (level.getBrightness(LightLayer.SKY,receiver)!=beforeSky
                        || level.getBrightness(LightLayer.BLOCK,receiver)!=beforeBlock)
                    throw new IllegalStateException("Resolved light changed across save/reload");
            }
            case "reload-remove", "reload-readd" -> {
                boolean add=phase.equals("reload-readd");
                fixture.put(source,fixture.state(add?"glowstone":"air"),LightBenchFixture.PRESERVE);
                fixture.fence(phase);
                if (level.getBrightness(LightLayer.BLOCK,receiver)!=(add?14:0))
                    throw new IllegalStateException("Remote seam after "+phase);
            }
            default -> throw new IllegalArgumentException(phase);
        }
    }
}
