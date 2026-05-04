package me.roundaround.allay.publish.http;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Tiny {@code multipart/form-data} body builder for the mod-hosting
 * upload endpoints (SPEC §5.14). Modrinth's {@code POST /version} and
 * CurseForge's {@code POST /api/projects/{id}/upload-file} both want
 * a JSON metadata part plus one or more file parts; that's the entire
 * surface this class covers.
 *
 * <p>Returns an {@link HttpRequest.BodyPublisher} ready to feed into a
 * Java 11 {@link java.net.http.HttpClient} request, plus the boundary
 * string the {@code Content-Type} header needs (the caller has to set
 * the header — there's no way to do it from the publisher itself).
 *
 * <p>Buffer-the-whole-body model is fine for the kilobytes of JSON
 * Allay sends + the megabytes of JAR a typical mod ships. If a
 * consumer ever ships a 500 MB JAR we can revisit with a streaming
 * publisher; for now the simpler design wins.
 */
public final class MultipartBody {

    private final String boundary;
    private final List<Part> parts = new ArrayList<>();

    public MultipartBody() {
        this.boundary = "AllayBoundary" + UUID.randomUUID().toString().replace("-", "");
    }

    /**
     * Add a JSON-typed part. Modrinth's {@code data} field uses this with
     * field name {@code "data"}; CurseForge's {@code metadata} field uses
     * field name {@code "metadata"}.
     */
    public MultipartBody addJsonPart(String fieldName, String json) {
        parts.add(new Part(fieldName, fieldName, "application/json",
                json.getBytes(StandardCharsets.UTF_8)));
        return this;
    }

    /**
     * Add a file part. Modrinth uses the file's name as both the field
     * name and the filename — pass {@code fileName} for both. CurseForge
     * uses field name {@code "file"} and the actual JAR filename.
     */
    public MultipartBody addFilePart(String fieldName, String fileName, Path filePath) throws IOException {
        parts.add(new Part(fieldName, fileName, "application/java-archive",
                Files.readAllBytes(filePath)));
        return this;
    }

    public String boundary() {
        return boundary;
    }

    /** Content-Type header value for the request: {@code multipart/form-data; boundary=...}. */
    public String contentType() {
        return "multipart/form-data; boundary=" + boundary;
    }

    public HttpRequest.BodyPublisher bodyPublisher() throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        for (Part part : parts) {
            writePartHeader(buf, part);
            buf.write(part.bytes);
            buf.write("\r\n".getBytes(StandardCharsets.UTF_8));
        }
        // Closing boundary.
        buf.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return HttpRequest.BodyPublishers.ofByteArray(buf.toByteArray());
    }

    private void writePartHeader(ByteArrayOutputStream buf, Part part) throws IOException {
        StringBuilder header = new StringBuilder();
        header.append("--").append(boundary).append("\r\n");
        header.append("Content-Disposition: form-data; name=\"").append(part.fieldName).append("\"");
        if (part.fileName != null && !part.fileName.equals(part.fieldName)
                || part.contentType.equals("application/java-archive")) {
            // Files always carry a filename disposition. JSON parts don't.
            header.append("; filename=\"").append(part.fileName).append("\"");
        }
        header.append("\r\n");
        header.append("Content-Type: ").append(part.contentType).append("\r\n");
        header.append("\r\n");
        buf.write(header.toString().getBytes(StandardCharsets.UTF_8));
    }

    private record Part(String fieldName, String fileName, String contentType, byte[] bytes) {
    }
}
