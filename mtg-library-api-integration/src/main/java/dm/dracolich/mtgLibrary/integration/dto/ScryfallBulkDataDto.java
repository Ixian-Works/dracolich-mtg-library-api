package dm.dracolich.mtgLibrary.integration.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

// One entry from GET /bulk-data — describes a downloadable file.
// Since late 2026 Scryfall serves each file as gzipped JSON Lines at jsonl_download_uri; the old
// download_uri, a JSON array, is gone from the answer (Ixian-Works/dracolich-mtg-library-api#40).
@JsonIgnoreProperties(ignoreUnknown = true)
public record ScryfallBulkDataDto(
        String id,
        String type,
        String name,
        String description,
        @JsonProperty("jsonl_download_uri") String jsonlDownloadUri,
        @JsonProperty("updated_at") String updatedAt,
        @JsonProperty("size") Long size,
        @JsonProperty("content_type") String contentType,
        @JsonProperty("content_encoding") String contentEncoding
) {

    /** Where to download this file, or an error naming the file when Scryfall gave no address. */
    public String requireDownloadUri() {
        if (jsonlDownloadUri == null || jsonlDownloadUri.isBlank()) {
            throw new IllegalStateException("Scryfall's " + type + " bulk data has no jsonl_download_uri");
        }
        return jsonlDownloadUri;
    }
}
