package gob.regionancash.content.service;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import gob.regionancash.content.model.Block;
import gob.regionancash.content.model.Box;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotFoundException;

@ApplicationScoped
public class BlockFacade {

	private static final String BLOCK_MODULE = "Block";
	private static final String DEFAULT_THEME = "garland";
	private static final Set<String> SORT_FIELDS = Set.of(
			"bid",
			"module",
			"delta",
			"theme",
			"status",
			"weight",
			"region",
			"custom",
			"throttle",
			"visibility",
			"pages",
			"title",
			"cache");

	@Inject
	EntityManager entityManager;

	public Map<String, Object> load(
			int first,
			int pageSize,
			String sortField,
			Map<String, Object> filters) {
		if (first < 0 || pageSize <= 0) {
			throw new BadRequestException("first must be >= 0 and pageSize must be > 0");
		}

		Object themeFilter = filters == null ? null : filters.get("theme");
		String theme = themeFilter == null || themeFilter.toString().isBlank()
				? DEFAULT_THEME
				: themeFilter.toString();
		String selectedSortField = sortField == null || sortField.isBlank()
				? "region"
				: sortField;

		if (!SORT_FIELDS.contains(selectedSortField)) {
			throw new BadRequestException("Unsupported sort field: " + selectedSortField);
		}

		List<Block> data = entityManager
				.createQuery(
						"SELECT b FROM Block b WHERE b.theme = :theme ORDER BY b."
								+ selectedSortField,
						Block.class)
				.setParameter("theme", theme)
				.setFirstResult(first)
				.setMaxResults(pageSize)
				.getResultList();

		Long total = entityManager
				.createQuery(
						"SELECT COUNT(b) FROM Block b WHERE b.theme = :theme",
						Long.class)
				.setParameter("theme", theme)
				.getSingleResult();

		Map<String, Object> result = new HashMap<>();
		result.put("data", data);
		result.put("size", total);
		return result;
	}

	public List<Block> getBlockListByTheme(String theme) {
		return entityManager
				.createQuery(
						"SELECT b FROM Block b WHERE b.theme = :theme",
						Block.class)
				.setParameter("theme", theme)
				.getResultList();
	}

	public Block load(Integer id) {
		Block block = entityManager.find(Block.class, id);

		if (block != null
				&& BLOCK_MODULE.equals(block.getModule())
				&& block.getDelta() != null) {
			Integer boxId = parseInteger(block.getDelta(), "block delta");
			block.setExt(entityManager.find(Box.class, boxId));
		}

		return block;
	}

	@Transactional
	public void edit(Block entity) {
		saveBox(entity);

		if (entity.getBid() == null) {
			entityManager.persist(entity);
			return;
		}

		if (entityManager.find(Block.class, entity.getBid()) == null) {
			throw new NotFoundException("Block not found");
		}

		entityManager.merge(entity);
	}

	@Transactional
	public void create(Block entity) {
		entity.setBid(null);
		edit(entity);
	}

	public Object block(String operation, String delta) {
		if ("list".equals(operation)) {
			Map<String, Map<String, String>> blocks = new LinkedHashMap<>();

			for (Box box : entityManager
					.createQuery("SELECT b FROM Box b", Box.class)
					.getResultList()) {
				Map<String, String> item = new HashMap<>();
				item.put("info", box.getInfo());
				blocks.put(box.getBid().toString(), item);
			}

			return blocks;
		}

		if ("configure".equals(operation)) {
			return Map.of();
		}

		if ("view".equals(operation)) {
			Integer boxId = parseInteger(delta, "delta");
			Box box = entityManager.find(Box.class, boxId);

			if (box == null) {
				throw new NotFoundException("Block content not found");
			}

			return box.getFormat() == 2
					? parseStructuredBody(box.getBody())
					: Map.of("content", box.getBody());
		}

		throw new BadRequestException("Unsupported block operation: " + operation);
	}

	@Transactional
	public void remove(List<Block> selectedBlocks) {
		if (selectedBlocks == null || selectedBlocks.isEmpty()) {
			throw new BadRequestException("At least one block is required");
		}

		Set<Integer> boxIds = new HashSet<>();

		for (Block selected : selectedBlocks) {
			if (selected == null || selected.getBid() == null) {
				continue;
			}

			Block block = entityManager.find(Block.class, selected.getBid());
			if (block == null) {
				continue;
			}

			if (BLOCK_MODULE.equals(block.getModule()) && block.getDelta() != null) {
				boxIds.add(parseInteger(block.getDelta(), "block delta"));
			}

			entityManager.remove(block);
		}

		entityManager.flush();

		for (Integer boxId : boxIds) {
			String delta = boxId.toString();
			Long references = entityManager
					.createQuery(
							"SELECT COUNT(b) FROM Block b "
									+ "WHERE b.module = :module AND b.delta = :delta",
							Long.class)
					.setParameter("module", BLOCK_MODULE)
					.setParameter("delta", delta)
					.getSingleResult();

			if (references == 0) {
				Box box = entityManager.find(Box.class, boxId);
				if (box != null) {
					entityManager.remove(box);
				}
			}
		}
	}

	private void saveBox(Block block) {
		if (!BLOCK_MODULE.equals(block.getModule())) {
			return;
		}

		Box incomingBox = toBox(block.getExt());

		if (incomingBox.getBid() == null) {
			entityManager.persist(incomingBox);
			entityManager.flush();
		} else {
			Box existingBox = entityManager.find(Box.class, incomingBox.getBid());
			if (existingBox == null) {
				throw new NotFoundException("Block content not found");
			}

			existingBox.setBody(incomingBox.getBody());
			existingBox.setInfo(incomingBox.getInfo());
			existingBox.setFormat(incomingBox.getFormat());
			incomingBox = existingBox;
		}

		block.setDelta(incomingBox.getBid().toString());
	}

	private Box toBox(Object value) {
		if (value instanceof Box box) {
			if (box.getBody() == null) {
				box.setBody("");
			}
			if (box.getInfo() == null) {
				box.setInfo("");
			}
			return box;
		}

		if (!(value instanceof Map<?, ?> attributes)) {
			throw new BadRequestException("ext must contain block content");
		}

		Box box = new Box();
		box.setBid(parseOptionalInteger(attributes.get("bid"), "ext.bid"));
		box.setBody(stringValue(attributes.get("body")));
		box.setInfo(stringValue(attributes.get("info")));
		box.setFormat(parseOptionalShort(attributes.get("format"), (short) 0, "ext.format"));
		return box;
	}

	private Map<Object, Object> parseStructuredBody(String body) {
		Map<Object, Object> result = new HashMap<>();
		String[] lines = body.split("\\r?\\n");

		if (lines.length > 0) {
			result.put("src", lines[0]);
		}

		for (int index = 1; index < lines.length; index++) {
			int separator = lines[index].indexOf('=');

			if (separator < 0) {
				result.put(index - 1, lines[index]);
			} else {
				result.put(
						lines[index].substring(0, separator),
						lines[index].substring(separator + 1));
			}
		}

		return result;
	}

	private Integer parseInteger(String value, String field) {
		if (value == null || value.isBlank()) {
			throw new BadRequestException(field + " is required");
		}

		try {
			return Integer.valueOf(value);
		} catch (NumberFormatException e) {
			throw new BadRequestException(field + " must be an integer");
		}
	}

	private Integer parseOptionalInteger(Object value, String field) {
		if (value == null || value.toString().isBlank()) {
			return null;
		}
		return parseInteger(value.toString(), field);
	}

	private short parseOptionalShort(Object value, short defaultValue, String field) {
		if (value == null || value.toString().isBlank()) {
			return defaultValue;
		}

		try {
			return value instanceof Number number
					? number.shortValue()
					: Short.parseShort(value.toString());
		} catch (NumberFormatException e) {
			throw new BadRequestException(field + " must be a short integer");
		}
	}

	private String stringValue(Object value) {
		return value == null ? "" : value.toString();
	}
}
