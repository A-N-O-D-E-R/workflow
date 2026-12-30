package com.anode.workflow.storage.db.sql.common.repository;

import java.io.Serializable;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * CRUD operations of the JPA repositories of workflow entities.
 *
 * @param <T> entity type
 * @param <ID> identifier type
 */
public interface CommonRepository<T, ID extends Serializable> {

    /** Entity with this id, if any. */
    Optional<T> get(ID id);

    <S extends T> S save(S entity);

    <S extends T> S saveOrUpdate(S entity);

    <S extends T> S update(S entity);

    <S extends T> void saveCollection(Collection<S> objects);

    <S extends T> void saveOrUpdateCollection(Collection<S> objects);

    void delete(ID id);

    <S extends T> List<S> getAll();

    <S extends T> S getUniqueItem(String uniqueKeyName, String uniqueKeyValue);

    /** Entity read with a pessimistic lock (select for update); call inside a transaction. */
    <S extends T> S getLocked(ID id);
}
