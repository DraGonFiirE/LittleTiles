package team.creative.littletiles.common.packet.structure;

import java.util.HashSet;
import java.util.UUID;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.SectionPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;
import team.creative.littletiles.client.LittleTilesClient;
import team.creative.littletiles.client.mod.sodium.SodiumManager;
import team.creative.littletiles.client.render.block.DoorNeighbourFace;
import team.creative.littletiles.client.render.cache.LayeredBufferCache;
import team.creative.littletiles.client.render.cache.buffer.BufferCache;
import team.creative.littletiles.client.render.cache.build.RenderingLevelHandler;
import team.creative.littletiles.common.action.exception.LittleActionException;
import team.creative.littletiles.common.block.entity.BETiles;
import team.creative.littletiles.common.block.little.tile.parent.StructureParentCollection;
import team.creative.littletiles.common.entity.animation.LittleAnimationEntity;
import team.creative.littletiles.common.math.location.StructureLocation;
import team.creative.littletiles.common.mod.sable.SableManager;
import team.creative.littletiles.common.structure.LittleStructure;
import team.creative.littletiles.common.structure.connection.children.StructureChildConnection;
import team.creative.littletiles.common.structure.type.animation.LittleDoor;

public class StructureBlockToEntityPacket extends StructurePacket {
    
    public UUID uuid;
    
    public StructureBlockToEntityPacket() {}
    
    public StructureBlockToEntityPacket(StructureLocation location, LittleAnimationEntity entity) {
        super(location);
        this.uuid = entity.getUUID();
    }
    
    private void queueStructure(Long2ObjectMap<SectionPos> chunks, RenderingLevelHandler target, Level targetLevel, RenderingLevelHandler origin, Level originLevel,
            LittleStructure structure, LittleAnimationEntity entity, HashSet<StructureParentCollection> moving) throws LittleActionException {
        for (BETiles be : structure.blocks()) {
            
            BlockEntity block = entity.getSubLevel().getBlockEntity(be.getBlockPos());
            if (!(block instanceof BETiles))
                continue;
            
            BETiles targetBE = (BETiles) block;
            if (moving != null && be.getStructure(structure.getIndex()) instanceof StructureParentCollection group)
                moving.add(group);
            
            var pos = SectionPos.asLong(be.getBlockPos());
            SectionPos section = chunks.get(pos);
            if (section == null) {
                origin.getRenderChunk(be.getLevel(), pos).backToRAM();
                chunks.put(pos, section = SectionPos.of(be.getBlockPos()));
            }
            
            Vec3 offset = RenderingLevelHandler.offsetCorrection(target, targetLevel, origin, originLevel, section);
            int sectionIndex = target.sectionIndex(targetLevel, pos);
            
            synchronized (targetBE.render) {
                if (!targetBE.render.isInQueueOrBeforeBuilding())
                    continue;
                targetBE.render.additionalBuffers(x -> {
                    LayeredBufferCache layers = new LayeredBufferCache();
                    for (RenderType layer : RenderType.CHUNK_BUFFER_LAYERS) {
                        BufferCache holder = be.render.buffers().extract(layer, structure.getIndex());
                        if (holder == null)
                            continue;
                        
                        if (offset != null)
                            holder.applyOffset(offset, sectionIndex);
                        layers.put(layer, holder);
                    }
                    
                    if (!layers.isEmpty())
                        x.additional(uuid, layers);
                });
            }
        }
        
        for (StructureChildConnection child : structure.children.all()) {
            if (child.isLinkToAnotherWorld())
                continue;
            try {
                queueStructure(chunks, target, targetLevel, origin, originLevel, child.getStructure(), entity, moving);
            } catch (LittleActionException e) {}
        }
    }
    
    @Override
    public void execute(Player player, LittleStructure structure) {
        try {
            requiresClient(player);
            Long2ObjectMap<SectionPos> chunks = new Long2ObjectOpenHashMap<>();
            LittleAnimationEntity ani = (LittleAnimationEntity) LittleTilesClient.ANIMATION_HANDLER.find(uuid);
            Level level = structure.getStructureLevel();
            var pos = structure.getStructurePos();
            var origin = RenderingLevelHandler.of(level, pos);
            HashSet<StructureParentCollection> moving = structure instanceof LittleDoor door && door.currentIndex() == 0 &&
                    (origin == RenderingLevelHandler.VANILLA || origin == SodiumManager.RENDERING_LEVEL) && !SableManager.isSubLevel(level, pos) ? new HashSet<>() : null;
            queueStructure(chunks, RenderingLevelHandler.of(ani.getSubLevel(), null), ani.getSubLevel(), origin, level, structure, ani, moving);
            if (moving != null)
                DoorNeighbourFace.collect(ani, moving, LittleTilesClient.ANIMATION_HANDLER.doorFaces);
        } catch (LittleActionException | ClassCastException e) {
            e.printStackTrace();
        }
    }
    
}
