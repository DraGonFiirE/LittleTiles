package team.creative.littletiles.client.render.block;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;

import com.google.common.collect.Iterables;
import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.SectionPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.RenderTypeHelper;
import net.neoforged.neoforge.client.model.lighting.FlatQuadLighter;
import net.neoforged.neoforge.client.model.lighting.SmoothQuadLighter;
import team.creative.creativecore.client.render.box.QuadGeneratorContext;
import team.creative.creativecore.client.render.face.RenderBoxFaceSpecial;
import team.creative.creativecore.client.render.model.CreativeQuadLighter;
import team.creative.creativecore.common.level.LevelAccessorFake;
import team.creative.creativecore.common.util.math.base.Axis;
import team.creative.creativecore.common.util.math.base.Facing;
import team.creative.creativecore.common.util.mc.ColorUtils;
import team.creative.littletiles.LittleTiles;
import team.creative.littletiles.client.render.cache.buffer.BufferCache;
import team.creative.littletiles.client.render.cache.buffer.BufferCollection;
import team.creative.littletiles.client.render.cache.build.RenderingLevelHandler;
import team.creative.littletiles.client.render.tile.LittleRenderBox;
import team.creative.littletiles.common.block.entity.BETiles;
import team.creative.littletiles.common.block.little.tile.parent.StructureParentCollection;
import team.creative.littletiles.common.entity.LittleEntity;
import team.creative.littletiles.common.grid.LittleGrid;
import team.creative.littletiles.common.math.box.LittleBox;
import team.creative.littletiles.common.structure.attribute.LittleStructureAttribute;

public class DoorNeighbourFace {

    private static final Minecraft mc = Minecraft.getInstance();
    private static final FlatQuadLighter FLAT = new FlatQuadLighter(mc.getBlockColors());
    private static final SmoothQuadLighter SMOOTH = new SmoothQuadLighter(mc.getBlockColors());

    public static void collect(LittleEntity door, Set<StructureParentCollection> moving, List<DoorNeighbourFace> faces) {
        for (var group : moving) {
            if (LittleStructureAttribute.noCollision(group.getAttribute()))
                continue;
            var source = group.getBE();
            for (Facing facing : Facing.VALUES) {
                collect(door, moving, group, source, facing, false, faces);
                var pos = source.getBlockPos().relative(facing.toVanilla());
                if (mc.level.hasChunkAt(pos) && mc.level.getBlockEntity(pos) instanceof BETiles be && be.hasLoaded())
                    collect(door, moving, group, be, facing.opposite(), true, faces);
            }
        }
    }

    private static boolean overlaps(LittleBox box, int scale, LittleBox part, int partScale, Axis axis) {
        return box.getMin(axis) * scale < part.getMax(axis) * partScale && box.getMax(axis) * scale > part.getMin(axis) * partScale;
    }

    private static void collect(LittleEntity door, Set<StructureParentCollection> moving, StructureParentCollection group, BETiles be, Facing facing, boolean outside,
            List<DoorNeighbourFace> faces) {
        var grid = LittleGrid.max(be.getGrid(), group.getGrid());
        int scale = grid.count / be.getGrid().count;
        int partScale = grid.count / group.getGrid().count;
        for (var pair : be.allTiles()) {
            if (moving.contains(pair.key))
                continue;
            for (LittleBox box : pair.value) {
                var state = box.getFaceState(facing);
                if (state.outside() != outside || !(state.coveredFully() || state.partially() && pair.value.isTranslucent()))
                    continue;
                int plane = outside ? (facing.positive ? 0 : grid.count) : box.get(facing) * scale;
                List<LittleBox> contact = new ArrayList<>();
                for (var tile : group)
                    if (tile.doesProvideSolidFace() || tile.canBeRenderCombined(pair.value))
                        for (var part : tile)
                            if (part.get(facing.opposite()) * partScale == plane && overlaps(box, scale, part, partScale, facing.one()) &&
                                    overlaps(box, scale, part, partScale, facing.two())) {
                                var copy = part.copy();
                                if (partScale != 1)
                                    copy.convertTo(group.getGrid(), grid);
                                contact.add(copy);
                            }
                if (contact.isEmpty())
                    continue;
                for (RenderType layer : RenderType.CHUNK_BUFFER_LAYERS) {
                    if (!pair.value.canRenderInLayer(layer))
                        continue;
                    var cube = pair.key.getRenderingBox(pair.value, box.copy(), layer);
                    if (cube != null)
                        faces.add(new DoorNeighbourFace(door, be, cube, facing, layer, contact, grid, outside));
                }
            }
        }
    }

    private final LittleEntity door;
    private final BETiles be;
    private final LittleRenderBox cube;
    final RenderType layer;
    private final CompletableFuture<List<BakedQuad>> quads;
    private final long expires;
    volatile BufferCache built;

    private DoorNeighbourFace(LittleEntity door, BETiles be, LittleRenderBox cube, Facing facing, RenderType layer, List<LittleBox> contact, LittleGrid common, boolean outside) {
        this.door = door;
        this.be = be;
        this.cube = cube;
        this.layer = layer;
        expires = be.getLevel().getGameTime() + 40;
        var pos = be.getBlockPos();
        var level = new LevelAccessorFake();
        level.set(be.getLevel(), pos, cube.state);
        var model = mc.getBlockRenderer().getBlockModel(cube.state);
        var data = model.getModelData(level, pos, cube.state, level.getModelData(pos));
        var grid = be.getGrid();
        quads = CompletableFuture.supplyAsync(() -> {
            var face = cube.box.generateFace(grid, facing);
            if (face == null)
                return List.<BakedQuad>of();
            if (grid != common)
                face.convertTo(common);
            if (outside)
                face.move(facing);
            for (var box : contact)
                box.fill(face);
            // Render just the part hidden by the door. Already visible glass must not be drawn twice.
            for (boolean[] row : face.filled)
                for (int i = 0; i < row.length; i++)
                    row[i] = !row[i];
            var fans = face.generateFans();
            if (fans.isEmpty())
                return List.<BakedQuad>of();
            cube.setFace(facing, new RenderBoxFaceSpecial(fans, (float) face.grid.pixelLength));
            return cube.getBakedQuad(new QuadGeneratorContext(), level, pos, cube.getOffset(), cube.state, model, data, facing, layer, RandomSource.create(), true, ColorUtils.WHITE);
        }, Util.backgroundExecutor()).exceptionally(error -> {
            LittleTiles.LOGGER.error("Could not build temporary door face", error);
            return List.of();
        });
        if (be.render.doorFaces == null)
            be.render.doorFaces = new ConcurrentLinkedQueue<>();
        be.render.doorFaces.add(this);
    }

    public boolean discard() {
        be.render.doorFaces.remove(this);
        if (be.render.doorFaces.isEmpty())
            be.render.doorFaces = null;
        return true;
    }

    public boolean render(PoseStack pose, MultiBufferSource source, Vec3 cam) {
        var ready = quads.getNow(null);
        if (door.isRemoved() || be.isRemoved() || be.getLevel() != mc.level || mc.level.getGameTime() >= expires || uploaded() || (ready != null && ready.isEmpty()))
            return discard();
        if (ready == null)
            return false;
        var pos = be.getBlockPos();
        var lighter = Minecraft.useAmbientOcclusion() && cube.state.getLightEmission(mc.level, pos) == 0 ? SMOOTH : FLAT;
        pose.pushPose();
        try {
            pose.translate(pos.getX() - cam.x, pos.getY() - cam.y, pos.getZ() - cam.z);
            lighter.setup(mc.level, pos, be.getBlockState());
            ((CreativeQuadLighter) lighter).setState(cube.state);
            ((CreativeQuadLighter) lighter).setCustomTint(cube.color);
            var consumer = source.getBuffer(RenderTypeHelper.getMovingBlockRenderType(layer));
            for (BakedQuad quad : ready)
                lighter.process(consumer, pose.last(), quad, OverlayTexture.NO_OVERLAY);
        } finally {
            ((CreativeQuadLighter) lighter).setCustomTint(-1);
            lighter.reset();
            pose.popPose();
        }
        return false;
    }

    public boolean uploaded(long section, RenderType layer, BufferCollection buffers) {
        if (this.layer != layer || SectionPos.asLong(be.getBlockPos()) != section || !matches(buffers))
            return false;
        return discard();
    }

    private boolean matches(BufferCollection buffers) {
        var buffer = built;
        return buffer != null && buffers != null && Iterables.contains(buffers.buffers(), buffer);
    }

    private boolean uploaded() {
        if (built == null)
            return false;
        var pos = be.getBlockPos();
        var section = RenderingLevelHandler.of(mc.level, pos).getRenderChunk(mc.level, SectionPos.asLong(pos));
        var uploaded = section == null ? null : section.getLastUploaded();
        return uploaded != null && matches(uploaded.get(layer));
    }
}
