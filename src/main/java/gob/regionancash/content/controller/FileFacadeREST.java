package gob.regionancash.content.controller;

import java.util.ArrayList;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.text.Normalizer;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.InternalServerErrorException;
import jakarta.annotation.security.PermitAll;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.FormParam;
import org.jboss.resteasy.reactive.PartType;
import org.jboss.resteasy.reactive.RestForm;
import org.jboss.resteasy.reactive.multipart.FileUpload;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.nio.charset.StandardCharsets;
import java.util.Base64;


@Path("file")
public class FileFacadeREST {

    public static class FDR {

        public String folder;

    }

    @DELETE
    @Path("{encodedPath}")
    public Object deleteByPath(
            @PathParam("encodedPath") String encodedPath) {

        String padding = "=".repeat(
                (4 - encodedPath.length() % 4) % 4);

        String path = new String(
                Base64.getUrlDecoder().decode(encodedPath + padding),
                StandardCharsets.UTF_8);

        return deleteFile(path);
    }

    @DELETE
    @Consumes(MediaType.APPLICATION_JSON)
    public Object deleteByBody(Map<String, Object> body) {

        String path = body != null
                ? (String) body.get("path")
                : null;

        return deleteFile(path);
    }

    private Object deleteFile(String path) {

        if (path == null || path.isBlank()) {
            throw new BadRequestException("Path is required");
        }

        java.nio.file.Path file = java.nio.file.Paths.get(path);

        if (!Files.exists(file)) {
            throw new NotFoundException(
                    "File not found: " + path);
        }

        try {
            Files.delete(file);
        } catch (IOException e) {
            e.printStackTrace();

            throw new InternalServerErrorException(
                    "Could not delete: " + path + " - " + e.getMessage());
        }

        return Map.of(
                "path", path,
                "deleted", true);
    }

    @POST
    public Object get(Map<String, Object> m) throws IOException {

        String f = (String) m.get("current");

        int page = Math.max(1, parseInt(m.get("page"), 1));
        int size = Math.max(1,
                Math.min(100, parseInt(m.get("size"), 50)));

        String filter = Objects.toString(
                m.getOrDefault("filter", ""), "").trim().toLowerCase(Locale.ROOT);

        List<Map<String, Object>> list = new ArrayList<>();
        List<Map<String, Object>> parents = new ArrayList<>();

        if (f == null) {
            for (File drive : File.listRoots()) {
                String path = drive.getAbsolutePath();

                if (path.matches("^[A-Za-z]:[/\\\\]$")) {
                    path = path.substring(0, 2);
                }

                list.add(Map.of(
                        "path", path,
                        "type", "D"));
            }

            return Map.of(
                    "parents", parents,
                    "data", list);
        }

        if (f.matches("^[A-Za-z]:$")) {
            f += File.separator;
        }

        java.nio.file.Path directory = Paths.get(f).toRealPath();

        // IMPORTANTE:
        // Antes de listar, validar que directory esté dentro
        // de las rutas autorizadas para el usuario.

        if (!Files.isDirectory(directory)) {
            throw new IllegalArgumentException(
                    "La ruta no es un directorio");
        }

        long offset = (long) (page - 1) * size;

        long total;

        try (Stream<java.nio.file.Path> stream = Files.list(directory)) {
            total = stream
                    .filter(p -> matchesFilter(p, filter))
                    .count();
        }

        try (Stream<java.nio.file.Path> stream = Files.list(directory)) {

            List<java.nio.file.Path> selected = stream
                    .filter(p -> matchesFilter(p, filter))
                    .sorted(Comparator.comparing(
                            p -> p.getFileName()
                                    .toString()
                                    .toLowerCase(Locale.ROOT)))
                    .skip(offset)
                    .limit(size)
                    .collect(Collectors.toList());

            for (java.nio.file.Path path : selected) {
                File file = path.toFile();

                list.add(Map.of(
                        "path", file.getAbsolutePath(),
                        "lastModified", file.lastModified(),
                        "name", file.getName(),
                        "type", file.isFile() ? "F" : "D",
                        "length", file.length()));
            }
        }

        File current = directory.toFile();

        while (current != null) {
            String path = current.getAbsolutePath();

            if (current.getParentFile() == null
                    && path.matches("^[A-Za-z]:[/\\\\]$")) {
                path = path.substring(0, 2);
            }

            parents.add(0, Map.of(
                    "name", current.getName().isEmpty()
                            ? path
                            : current.getName(),
                    "path", path));

            current = current.getParentFile();
        }

        return Map.of(
                "parents", parents,
                "data", list,
                "pagination", Map.of(
                        "page", page,
                        "size", size,
                        "total", total,
                        "totalPages", (total + size - 1) / size));
    }

    private boolean matchesFilter(java.nio.file.Path path, String filter) {
        return filter.isEmpty()
                || path.getFileName()
                        .toString()
                        .toLowerCase(Locale.ROOT)
                        .contains(filter);
    }

    private int parseInt(Object value, int defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value.toString());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    @POST
    @Path("download")
    @PermitAll
    @Produces(MediaType.APPLICATION_OCTET_STREAM)
    public Response downloadFilePost(Map<String, Object> m) {
        return this.downloadFile((String) m.get("folder"));
    }

    @GET
    @Path("download")
    @PermitAll
    @Produces(MediaType.APPLICATION_OCTET_STREAM)
    public Response downloadFile(@QueryParam("filename") String filename) {
        try {
            File file = new File(filename);
            if (file.isDirectory()) {
                file = compressTemporaryCompress(file);
            }
            FileInputStream fileInputStream = new FileInputStream(file);
            Response.ResponseBuilder responseBuilder = Response.ok(fileInputStream);
            responseBuilder.header("Content-Disposition", "attachment; filename=\"" + file.getName() + "\"");
            return responseBuilder.build();
        } catch (IOException e) {
            return Response.serverError().entity("Error downloading file: " + e.getMessage()).build();
        }
    }

    private File compressTemporaryCompress(File directory) throws IOException {
        // Create a temporary zip file
        File zipFile = File.createTempFile(directory.getName(), ".zip");

        try (FileOutputStream fos = new FileOutputStream(zipFile);
                ZipOutputStream zos = new ZipOutputStream(fos)) {
            zipDirectory(directory, directory.getName(), zos);
        }

        return zipFile;
    }

    private void zipDirectory(File folder, String parentFolder, ZipOutputStream zos) throws IOException {
        for (File file : folder.listFiles()) {
            if (file.isDirectory()) {
                zipDirectory(file, parentFolder + "/" + file.getName(), zos);
                continue;
            }

            zos.putNextEntry(new ZipEntry(parentFolder + "/" + file.getName()));

            try (FileInputStream fis = new FileInputStream(file)) {
                byte[] buffer = new byte[1024];
                int length;
                while ((length = fis.read(buffer)) > 0) {
                    zos.write(buffer, 0, length);
                }
            }

            zos.closeEntry();
        }
    }

    @POST
    @Path("upload")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    public Object upload(MultipartBody body) throws IOException {

        String fileName = body.file.fileName();

        String simplifiedFileName = simplifyFileName(fileName)
                .replace(" ", "");

        int dot = simplifiedFileName.lastIndexOf('.');

        if (dot > -1) {
            simplifiedFileName = simplifiedFileName.substring(0, dot).toUpperCase()
                    + "."
                    + simplifiedFileName.substring(dot + 1);
        }

        java.nio.file.Path path;
        boolean isTmp;

        if (body.dst != null && !body.dst.isBlank()) {

            path = Paths.get(body.dst);

            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }

            isTmp = false;

        } else {

            path = Files.createTempFile(
                    "___",
                    simplifiedFileName);

            isTmp = true;
        }

        Files.copy(
                body.file.uploadedFile(),
                path,
                StandardCopyOption.REPLACE_EXISTING);

        if (isTmp) {
            String tmp = "f_" + System.currentTimeMillis();

            return Map.of(
                    "fileName", fileName,
                    "tmp", tmp,
                    "tempFile", path.getFileName().toString(),
                    "simplifyFileName", simplifiedFileName);
        }

        return Map.of(
                "fileName", fileName,
                "simplifyFileName", simplifiedFileName,
                "path", path.getFileName().toString());
    }

    public static String simplifyFileName(String input) {
        String name = Normalizer
                .normalize(input.trim(), Normalizer.Form.NFD)
                .replaceAll("[^\\p{ASCII}]", "")
                .replaceAll("\\s+", "")
                .replace("*", "");

        int dot = name.lastIndexOf('.');

        if (dot > -1) {
            return name.substring(0, dot).toUpperCase()
                    + "."
                    + name.substring(dot + 1);
        }

        return name.toUpperCase();
    }

    public static class MultipartBody {

        @RestForm("file")
        @PartType(MediaType.APPLICATION_OCTET_STREAM)
        public FileUpload file;

        @RestForm("dst")
        @PartType(MediaType.TEXT_PLAIN)
        public String dst;

    }

}