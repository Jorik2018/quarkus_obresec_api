package gob.regionancash.content.controller;

import java.util.HashMap;
import java.util.Map;

import gob.regionancash.content.dto.NodeDTO;
import gob.regionancash.content.model.Node;
import gob.regionancash.content.model.NodeRevision;
import gob.regionancash.content.service.NodeFacade;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Response;

@Path("node")
public class NodeFacadeREST {

	@Inject
	NodeFacade nodeFacade;

	@POST
	public Response post(Node entity) {
		NodeRevision incomingRevision = entity == null ? null : entity.getRevision();
		if (incomingRevision == null || incomingRevision.getId() == null) {
			return Response
					.status(Response.Status.BAD_REQUEST)
					.entity("Revision inválida")
					.build();
		}

		NodeRevision revision = nodeFacade.updateRevision(incomingRevision);
		return Response.ok(revision).build();
	}

	@GET
	@Path("{id}")
	public Response load(
			@PathParam("id") Integer id,
			@QueryParam("ref") String ref) {
		Node node = nodeFacade.load(id, ref);

		if (node == null) {
			throw new NotFoundException("Node not found");
		}

		return Response.ok(new NodeDTO(node)).build();
	}

	@GET
	@Path("{from}/{to}")
	public Map<String, Object> page(
			@PathParam("from") int from,
			@PathParam("to") int size,
			@QueryParam("title") String title,
			@QueryParam("dst") String dst,
			@QueryParam("details") Boolean details) {
		Map<String, Object> filters = new HashMap<>();
		filters.put("title", title);
		filters.put("dst", dst);
		filters.put("details", details);
		return nodeFacade.load(from, size, null, filters);
	}

	@GET
	public Response get(@QueryParam("dst") String dst) {
		Node node = nodeFacade.getByDestination(dst);

		if (node == null) {
			throw new NotFoundException("Node or menu route not found");
		}

		return Response.ok(node).build();
	}
}
