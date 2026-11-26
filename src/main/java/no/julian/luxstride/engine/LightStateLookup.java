package no.julian.luxstride.engine;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.phys.shapes.Shapes;

public final class LightStateLookup {
    private LightStateLookup() {
    }

    public static BlockState getProtoState(ProtoChunk chunk, BlockPos pos) {
        int y = pos.getY();
        if (chunk.isOutsideBuildHeight(y)) {
            return Blocks.VOID_AIR.defaultBlockState();
        }
        return getSectionState(chunk.getSection(chunk.getSectionIndex(y)), pos);
    }

    public static BlockState getSectionState(LevelChunkSection section, BlockPos pos) {
        return section.hasOnlyAir()
            ? Blocks.AIR.defaultBlockState()
            : section.getBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
    }

    public static boolean isEmptyShape(BlockState state) {
        return !state.canOcclude() || !state.useShapeForLightOcclusion();
    }

    public static boolean areBothShapesEmpty(BlockState first, BlockState second) {
        return isEmptyShape(first) && isEmptyShape(second);
    }

    public static boolean isSkyEdgeOccluded(BlockState upper, BlockState lower) {
        if (lower.getLightDampening() != 0) {
            return true;
        }
        if (areBothShapesEmpty(upper, lower)) {
            return false;
        }
        return Shapes.faceShapeOccludes(
            isEmptyShape(upper) ? Shapes.empty() : upper.getFaceOcclusionShape(Direction.DOWN),
            isEmptyShape(lower) ? Shapes.empty() : lower.getFaceOcclusionShape(Direction.UP)
        );
    }
}
