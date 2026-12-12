package gob.regionancash.content.controller;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import gob.regionancash.content.model.Block;
import gob.regionancash.content.service.BlockFacade;
import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

@Path("block")
public class BlockFacadeREST {

	@Inject
	BlockFacade blockFacade;

	@POST
	public Response save(Block entity) {
		if (entity == null) {
			throw new BadRequestException("Block is required");
		}

		blockFacade.edit(entity);
		return Response.ok(entity).build();
	}

	@GET
	@Path("{id}")
	public Response load(@PathParam("id") Integer id) {
		Block block = blockFacade.load(id);

		if (block == null) {
			throw new NotFoundException("Block not found");
		}

		return Response.ok(block).build();
	}

	@GET
	@Path("{from}/{size}")
	public Map<String, Object> page(
			@PathParam("from") int from,
			@PathParam("size") int size,
			@QueryParam("theme") String theme,
			@QueryParam("sortField") String sortField) {
		Map<String, Object> filters = new HashMap<>();
		filters.put("theme", theme);
		return blockFacade.load(from, size, sortField, filters);
	}

	@GET
	@Path("theme/{theme}")
	public List<Block> getBlockListByTheme(@PathParam("theme") String theme) {
		return blockFacade.getBlockListByTheme(theme);
	}

	@GET
	public Response moduleOperation(
			@QueryParam("op") String operation,
			@QueryParam("delta") String delta) {
		return Response.ok(blockFacade.block(operation, delta)).build();
	}

	@DELETE
	@Consumes(MediaType.APPLICATION_JSON)
	public Response remove(List<Block> selectedBlocks) {
		blockFacade.remove(selectedBlocks);
		return Response.ok(true).build();
	}
}
