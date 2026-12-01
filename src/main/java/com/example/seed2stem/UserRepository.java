package com.example.seed2stem;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {

    Optional<User> findByEmail(String email);

    boolean existsByEmail(String email);

    List<User> findByAccountType(AccountType accountType);

    long countByAccountType(AccountType accountType);

    List<User> findAllByOrderByFirstNameAscLastNameAsc();
}
