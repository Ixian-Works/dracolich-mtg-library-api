package dm.dracolich.mtgLibrary.web.mapper;

import dm.dracolich.mtgLibrary.dto.GameFormatDto;
import dm.dracolich.mtgLibrary.web.entity.GameFormatEntity;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(componentModel = "spring", injectionStrategy = InjectionStrategy.FIELD)
public interface GameFormatMapper {
    // Worked out from the cards, not stored with the format: GameFormatServiceImpl sets it.
    @Mapping(target = "legalityKnown", ignore = true)
    GameFormatDto entityToDto(GameFormatEntity entity);
    GameFormatEntity dtoToEntity(GameFormatDto dto);
}
