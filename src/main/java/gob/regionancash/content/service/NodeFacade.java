package gob.regionancash.content.service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.jboss.logging.Logger;

import gob.regionancash.content.dto.NodeDTO;
import gob.regionancash.content.model.MenuRouter;
import gob.regionancash.content.model.Node;
import gob.regionancash.content.model.NodeRevision;
import gob.regionancash.content.model.UrlAlias;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.client.Entity;

@ApplicationScoped
public class NodeFacade {

	private static final Logger LOG = Logger.getLogger(NodeFacade.class);
	private static final String NODE_PATH = "node/";
	private static final String DEFAULT_LANGUAGE = "es";
	private static final String DEFAULT_TYPE = "story";
	private static final String SANITIZE_URL = "http://localhost/html/api";

	@Inject
	EntityManager entityManager;

	private final Client client = ClientBuilder.newClient();

	public Node load(Integer id, String ref) {
		Node node = entityManager.find(Node.class, id);
		if (node == null) {
			return null;
		}

		if (node.getVid() != null) {
			node.setRevision(entityManager.find(NodeRevision.class, node.getVid()));
		}

		List<UrlAlias> aliases = getAliases(node.getId());
		Map<String, Object> ext = new HashMap<>();
		if (ref != null && !ref.isBlank()) {
			ext.put("ref", ref);
		}
		ext.put("urlAliasList", aliases);
		node.setExt(ext);
		node.setUrl(resolveUrl(node.getId(), aliases));
		return node;
	}

	public Map<String, Object> load(
			int first,
			int pageSize,
			String sortField,
			Map<String, Object> filters) {
		if (first < 0 || pageSize <= 0) {
			throw new BadRequestException("first must be >= 0 and pageSize must be > 0");
		}

		Map<String, Object> params = new HashMap<>();
		StringBuilder where = new StringBuilder("1 = 1");
		String title = stringFilter(filters, "title");
		String destination = stringFilter(filters, "dst");

		if (title != null) {
			where.append("""
					 AND n.vid IN (
					     SELECT revision.id
					     FROM NodeRevision revision
					     WHERE UPPER(revision.title) LIKE :title
					 )
					""");
			params.put("title", "%" + title.toUpperCase(Locale.ROOT) + "%");
		}

		if (destination != null) {
			List<Integer> nodeIds = findNodeIdsByDestination(destination);
			if (nodeIds.isEmpty()) {
				return Map.of("data", List.of(), "size", 0L);
			}
			where.append(" AND n.id IN :nodeIds");
			params.put("nodeIds", nodeIds);
		}

		TypedQuery<Long> countQuery = entityManager.createQuery(
				"SELECT COUNT(n) FROM Node n WHERE " + where,
				Long.class);
		params.forEach(countQuery::setParameter);
		Long total = countQuery.getSingleResult();

		TypedQuery<Node> nodeQuery = entityManager.createQuery(
				"SELECT n FROM Node n WHERE " + where + " ORDER BY n.id DESC",
				Node.class);
		params.forEach(nodeQuery::setParameter);
		List<Node> nodes = nodeQuery
				.setFirstResult(first)
				.setMaxResults(pageSize)
				.getResultList();

		populateUrls(nodes);
		if (Boolean.TRUE.equals(filters == null ? null : filters.get("details"))) {
			populateRevisions(nodes);
		}

		List<NodeDTO> data = nodes.stream().map(NodeDTO::new).toList();
		Map<String, Object> result = new HashMap<>();
		result.put("data", data);
		result.put("size", total);
		return result;
	}

	public NodeRevision view(int nodeId) {
		Node node = entityManager.find(Node.class, nodeId);
		if (node == null || node.getVid() == null) {
			return null;
		}
		return entityManager.find(NodeRevision.class, node.getVid());
	}

	public NodeRevision getNodeByUrl(String url) {
		List<UrlAlias> aliases = entityManager
				.createQuery(
						"SELECT alias FROM UrlAlias alias "
								+ "WHERE alias.dst = :destination ORDER BY alias.id DESC",
						UrlAlias.class)
				.setParameter("destination", url)
				.setMaxResults(1)
				.getResultList();

		if (aliases.isEmpty()) {
			return null;
		}

		Integer nodeId = parseNodeId(aliases.get(0).getSrc());
		Node node = load(nodeId, null);
		return node == null ? null : node.getRevision();
	}

	public Node getByDestination(String destination) {
		if (destination == null || destination.isBlank()) {
			throw new BadRequestException("dst is required");
		}

		List<UrlAlias> aliases = entityManager
				.createQuery(
						"SELECT alias FROM UrlAlias alias "
								+ "WHERE alias.dst = :destination ORDER BY alias.id DESC",
						UrlAlias.class)
				.setParameter("destination", destination)
				.setMaxResults(1)
				.getResultList();

		if (!aliases.isEmpty()) {
			Node node = load(parseNodeId(aliases.get(0).getSrc()), null);
			return node;
		}

		MenuRouter menuRouter = entityManager.find(MenuRouter.class, destination);
		if (menuRouter == null) {
			return null;
		}

		Node node = new Node();
		NodeRevision revision = new NodeRevision();
		revision.setTitle(menuRouter.getTitle());
		revision.setBody(menuRouter.getFile());
		node.setRevision(revision);
		return node;
	}

	@Transactional
	public NodeRevision edit(Node incoming) {
		if (incoming == null || incoming.getRevision() == null) {
			throw new BadRequestException("Node revision is required");
		}

		Node node = incoming.getId() == null
				? null
				: entityManager.find(Node.class, incoming.getId());
		if (incoming.getId() != null && node == null) {
			throw new NotFoundException("Node not found");
		}

		NodeRevision requestedRevision = incoming.getRevision();
		boolean createRevision = node == null || hasNewRevision(incoming.getExt());
		NodeRevision revision;
		if (createRevision) {
			revision = new NodeRevision();
			revision.setTitle(incoming.getTitle());
			revision.setBody(sanitizeBody(requestedRevision.getBody()));

			if (node != null) {
				revision.setNid(node.getId());
			}
			entityManager.persist(revision);
			entityManager.flush();

			if (node == null) {
				node = incoming;
				if (node.getType() == null) {
					node.setType(DEFAULT_TYPE);
				}
				if (node.getLanguage() == null) {
					node.setLanguage(DEFAULT_LANGUAGE);
				}
				if (node.getCreated() == 0) {
					node.setCreated(currentTimestamp());
				}
				node.setVid(revision.getId());
				node.setChanged(currentTimestamp());
				entityManager.persist(node);
				entityManager.flush();
				revision.setNid(node.getId());
				entityManager.merge(revision);
			} else {
				node.setVid(revision.getId());
				updateNodeFields(incoming, node);
				entityManager.merge(node);
			}
		} else {
			Integer revisionId = requestedRevision.getId() != null
					? requestedRevision.getId()
					: node.getVid();
			if (revisionId == null) {
				throw new BadRequestException("Node revision id is required");
			}

			revision = entityManager.find(NodeRevision.class, revisionId);
			if (revision == null || !node.getId().equals(revision.getNid())) {
				throw new NotFoundException("Node revision not found");
			}

			revision.setBody(sanitizeBody(requestedRevision.getBody()));
			revision.setTitle(incoming.getTitle());
			updateNodeFields(incoming, node);
			entityManager.merge(revision);
			entityManager.merge(node);
		}

		synchronizeAliases(incoming.getExt(), node.getId());
		return revision;
	}

	@Transactional
	public NodeRevision updateRevision(NodeRevision incomingRevision) {
		if (incomingRevision == null || incomingRevision.getId() == null) {
			throw new BadRequestException("Revision inválida");
		}

		NodeRevision revision = entityManager.find(
				NodeRevision.class,
				incomingRevision.getId());
		if (revision == null) {
			throw new NotFoundException("Revision no encontrada");
		}

		revision.setBody(sanitizeBody(incomingRevision.getBody()));
		return revision;
	}

	public Node prepareCreate(Map<String, Object> options) {
		Node node = new Node();
		node.setRevision(new NodeRevision());

		List<UrlAlias> aliases = new ArrayList<>();
		Object context = options == null ? null : options.get("context");
		if (context != null) {
			UrlAlias alias = new UrlAlias();
			alias.setDst(context + "/");
			aliases.add(alias);
		}

		Map<String, Object> ext = new HashMap<>();
		ext.put("urlAliasList", aliases);
		ext.put("uploadList", new ArrayList<>());
		ext.put("galleryList", new ArrayList<>());
		node.setExt(ext);
		return node;
	}

	@PreDestroy
	void closeClient() {
		client.close();
	}

	private String sanitizeBody(String body) {
		try {
			String[] sanitized = client
					.target(SANITIZE_URL)
					.request()
					.post(Entity.text(body == null ? "" : body), String[].class);
			if (sanitized == null || sanitized.length == 0 || sanitized[0] == null) {
				throw new IllegalStateException("Sanitizer returned no body");
			}
			return sanitized[0];
		} catch (ProcessingException e) {
			throw new IllegalStateException(
					"Could not call the HTML sanitizer at " + SANITIZE_URL,
					e);
		}
	}

	private List<Integer> findNodeIdsByDestination(String destination) {
		List<UrlAlias> aliases = entityManager
				.createQuery(
						"SELECT alias FROM UrlAlias alias "
								+ "WHERE LOWER(alias.dst) LIKE :destination",
						UrlAlias.class)
				.setParameter(
						"destination",
						destination.toLowerCase(Locale.ROOT) + "%")
				.getResultList();

		Set<Integer> nodeIds = new HashSet<>();
		for (UrlAlias alias : aliases) {
			try {
				nodeIds.add(parseNodeId(alias.getSrc()));
			} catch (BadRequestException ignored) {
				LOG.warnf("Ignoring malformed node alias source: %s", alias.getSrc());
			}
		}
		return new ArrayList<>(nodeIds);
	}

	private void populateUrls(List<Node> nodes) {
		if (nodes.isEmpty()) {
			return;
		}

		List<String> sources = nodes.stream()
				.map(node -> NODE_PATH + node.getId())
				.toList();
		List<UrlAlias> aliases = entityManager
				.createQuery(
						"SELECT alias FROM UrlAlias alias WHERE alias.src IN :sources",
						UrlAlias.class)
				.setParameter("sources", sources)
				.getResultList();

		Map<String, String> destinations = new HashMap<>();
		for (UrlAlias alias : aliases) {
			destinations.put(alias.getSrc(), alias.getDst());
		}

		for (Node node : nodes) {
			String source = NODE_PATH + node.getId();
			String destination = destinations.get(source);
			node.setUrl("/" + (destination == null || destination.isBlank()
					? source
					: destination));
		}
	}

	private void populateRevisions(List<Node> nodes) {
		List<Integer> revisionIds = nodes.stream()
				.map(Node::getVid)
				.filter(id -> id != null)
				.distinct()
				.toList();
		if (revisionIds.isEmpty()) {
			return;
		}

		List<NodeRevision> revisions = entityManager
				.createQuery(
						"SELECT revision FROM NodeRevision revision "
								+ "WHERE revision.id IN :ids",
						NodeRevision.class)
				.setParameter("ids", revisionIds)
				.getResultList();

		Map<Integer, NodeRevision> byId = new HashMap<>();
		for (NodeRevision revision : revisions) {
			byId.put(revision.getId(), revision);
		}

		for (Node node : nodes) {
			node.setRevision(byId.get(node.getVid()));
		}
	}

	private List<UrlAlias> getAliases(Integer nodeId) {
		return entityManager
				.createQuery(
						"SELECT alias FROM UrlAlias alias WHERE alias.src = :source",
						UrlAlias.class)
				.setParameter("source", NODE_PATH + nodeId)
				.getResultList();
	}

	private String resolveUrl(Integer nodeId, List<UrlAlias> aliases) {
		return aliases.stream()
				.map(UrlAlias::getDst)
				.filter(destination -> destination != null && !destination.isBlank())
				.findFirst()
				.map(destination -> "/" + destination)
				.orElse("/" + NODE_PATH + nodeId);
	}

	private void updateNodeFields(Node source, Node target) {
		if (source.getType() != null) {
			target.setType(source.getType());
		}
		if (source.getLanguage() != null) {
			target.setLanguage(source.getLanguage());
		}
		if (source.getTitle() != null) {
			target.setTitle(source.getTitle());
		}
		target.setUid(source.getUid());
		target.setStatus(source.getStatus());
		if (source.getCreated() > 0) {
			target.setCreated(source.getCreated());
		}
		target.setComment(source.getComment());
		target.setPromote(source.getPromote());
		target.setModerate(source.getModerate());
		target.setSticky(source.getSticky());
		target.setTnid(source.getTnid());
		target.setTranslate(source.getTranslate());
		target.setChanged(currentTimestamp());
	}

	private void synchronizeAliases(Object ext, Integer nodeId) {
		if (!(ext instanceof Map<?, ?> attributes)
				|| !attributes.containsKey("urlAliasList")) {
			return;
		}

		Object value = attributes.get("urlAliasList");
		if (!(value instanceof Collection<?> incomingAliases)) {
			throw new BadRequestException("urlAliasList must be an array");
		}

		String source = NODE_PATH + nodeId;
		List<UrlAlias> currentAliases = getAliases(nodeId);
		Map<Integer, UrlAlias> currentById = new HashMap<>();
		for (UrlAlias alias : currentAliases) {
			currentById.put(alias.getId(), alias);
		}

		Set<Integer> retainedIds = new HashSet<>();
		for (Object item : incomingAliases) {
			Map<?, ?> data = item instanceof UrlAlias alias
					? aliasToMap(alias)
					: item instanceof Map<?, ?> map
							? map
							: null;
			if (data == null) {
				throw new BadRequestException("Invalid urlAliasList item");
			}

			Integer id = parseOptionalInteger(
					data.containsKey("id") ? data.get("id") : data.get("pid"),
					"urlAliasList.id");
			String destination = data.get("dst") == null ? "" : data.get("dst").toString();
			if (destination.isBlank()) {
				continue;
			}

			UrlAlias alias;
			if (id == null) {
				alias = new UrlAlias();
			} else {
				alias = currentById.get(id);
				if (alias == null) {
					throw new BadRequestException("Alias does not belong to this node");
				}
				retainedIds.add(id);
			}

			alias.setSrc(source);
			alias.setDst(destination);
			alias.setLanguage(data.get("language") == null
					? DEFAULT_LANGUAGE
					: data.get("language").toString());
			if (id == null) {
				entityManager.persist(alias);
			}
		}

		for (UrlAlias alias : currentAliases) {
			if (!retainedIds.contains(alias.getId())) {
				entityManager.remove(alias);
			}
		}
	}

	private Map<String, Object> aliasToMap(UrlAlias alias) {
		Map<String, Object> data = new HashMap<>();
		data.put("id", alias.getId());
		data.put("dst", alias.getDst());
		data.put("language", alias.getLanguage());
		return data;
	}

	private boolean hasNewRevision(Object ext) {
		return ext instanceof Map<?, ?> attributes
				&& attributes.containsKey("newRevision");
	}

	private String stringFilter(Map<String, Object> filters, String name) {
		if (filters == null || filters.get(name) == null) {
			return null;
		}
		String value = filters.get(name).toString().trim();
		return value.isEmpty() ? null : value;
	}

	private Integer parseNodeId(String source) {
		if (source == null || !source.startsWith(NODE_PATH)) {
			throw new BadRequestException("Invalid node alias source");
		}
		Integer id = parseOptionalInteger(
				source.substring(NODE_PATH.length()),
				"node alias id");
		if (id == null) {
			throw new BadRequestException("Invalid node alias source");
		}
		return id;
	}

	private Integer parseOptionalInteger(Object value, String field) {
		if (value == null || value.toString().isBlank()) {
			return null;
		}
		try {
			return Integer.valueOf(value.toString());
		} catch (NumberFormatException e) {
			throw new BadRequestException(field + " must be an integer");
		}
	}

	private int currentTimestamp() {
		return (int) (System.currentTimeMillis() / 1000);
	}
}
