package repository;

import model.RegistroIdempotencia;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface JpaRegistroIdempotenciaRepository extends JpaRepository<RegistroIdempotencia, Long> {

    // Consulta a chave no escopo da filial e da operação, sem misturar registros de outras operações.
    Optional<RegistroIdempotencia> findByFilialIdAndOperacaoAndIdempotencyKey(
            Long filialId,
            String operacao,
            String idempotencyKey
    );
}
