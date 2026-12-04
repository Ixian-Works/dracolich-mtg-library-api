package dm.dracolich.mtgLibrary.web.mapper;

import dm.dracolich.mtgLibrary.dto.ArtPropertyDto;
import dm.dracolich.mtgLibrary.web.entity.ArtPropertyEntity;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ArtPropertyMapperTest {

    @Test
    void theArtistsNameReachesTheResponse() {
        ArtPropertyMapper mapper = Mappers.getMapper(ArtPropertyMapper.class);

        ArtPropertyDto dto = mapper.entityToDto(ArtPropertyEntity.builder()
                .artist("Matt Stewart").faceArtists(List.of("Matt Stewart", "Nils Hamm")).build());

        assertThat(dto.getArtist()).isEqualTo("Matt Stewart");
        assertThat(dto.getFaceArtists()).containsExactly("Matt Stewart", "Nils Hamm");
    }

    @Test
    void eachFacesImagesReachTheResponse() {
        ArtPropertyMapper mapper = Mappers.getMapper(ArtPropertyMapper.class);

        ArtPropertyDto dto = mapper.entityToDto(ArtPropertyEntity.builder()
                .imageUris(java.util.Map.of("normal", "front.jpg"))
                .faceImageUris(List.of(java.util.Map.of("normal", "front.jpg"), java.util.Map.of("normal", "back.jpg")))
                .build());

        assertThat(dto.getImageUris()).containsEntry("normal", "front.jpg");
        assertThat(dto.getFaceImageUris()).extracting(images -> images.get("normal")).containsExactly("front.jpg", "back.jpg");
    }
}
