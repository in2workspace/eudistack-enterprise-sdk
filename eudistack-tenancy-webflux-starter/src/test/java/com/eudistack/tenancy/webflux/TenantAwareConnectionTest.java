package com.eudistack.tenancy.webflux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;

import com.eudistack.tenancy.EudistackTenancyProperties;

import io.r2dbc.spi.Batch;
import io.r2dbc.spi.Connection;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.ConnectionFactoryMetadata;
import io.r2dbc.spi.ConnectionMetadata;
import io.r2dbc.spi.IsolationLevel;
import io.r2dbc.spi.Result;
import io.r2dbc.spi.Statement;
import io.r2dbc.spi.TransactionDefinition;
import io.r2dbc.spi.ValidationDepth;
import org.junit.jupiter.api.Test;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class TenantAwareConnectionTest {

    private final Connection delegate = mock(Connection.class);
    private final TenantAwareConnection connection = TenantAwareConnection.wrap(delegate, tenancy());

    @Test
    void beginTransaction_withDefinition_assumesTheTenantAfterBegin() {
        // Arrange
        TransactionDefinition definition = mock(TransactionDefinition.class);
        Statement statement = mock(Statement.class);
        Result result = mock(Result.class);
        when(delegate.beginTransaction(definition)).thenReturn(Mono.empty());
        when(delegate.createStatement(anyString())).thenReturn(statement);
        when(statement.execute()).thenAnswer(invocation -> Flux.just(result));
        when(result.getRowsUpdated()).thenReturn(Mono.just(0L));

        // Act & Assert
        StepVerifier.create(TenantReactiveContext.runWithTenant("acme",
                        Mono.from(connection.beginTransaction(definition))))
                .verifyComplete();

        verify(delegate).createStatement(
                "SET LOCAL ROLE \"role_tenant_acme\"; SET LOCAL search_path TO \"acme_flux\", public");
    }

    @Test
    void beginTransaction_invalidTenantInContext_failsBeforeAnySql() {
        // Arrange
        when(delegate.beginTransaction()).thenReturn(Mono.empty());
        when(delegate.rollbackTransaction()).thenReturn(Mono.empty());
        when(delegate.close()).thenReturn(Mono.empty());

        // Act & Assert
        StepVerifier.create(Mono.from(connection.beginTransaction())
                        .contextWrite(context -> context.put("tenantDomain", "Bad\"Slug")))
                .expectError(IllegalArgumentException.class)
                .verify();

        verify(delegate, never()).createStatement(anyString());
        verify(delegate).rollbackTransaction();
        verify(delegate).close();
    }

    @Test
    void close_twice_closesTheDelegateOnce() {
        // Arrange
        when(delegate.close()).thenReturn(Mono.empty());

        // Act & Assert
        StepVerifier.create(Mono.from(connection.close()).then(Mono.from(connection.close()))).verifyComplete();

        verify(delegate, times(1)).close();
    }

    @Test
    void otherMethods_any_delegateToTheConnection() {
        // Arrange
        Batch batch = mock(Batch.class);
        Statement statement = mock(Statement.class);
        ConnectionMetadata metadata = mock(ConnectionMetadata.class);
        Duration timeout = Duration.ofSeconds(3);
        when(delegate.commitTransaction()).thenReturn(Mono.empty());
        when(delegate.createBatch()).thenReturn(batch);
        when(delegate.createSavepoint("s")).thenReturn(Mono.empty());
        when(delegate.createStatement("SELECT 1")).thenReturn(statement);
        when(delegate.isAutoCommit()).thenReturn(true);
        when(delegate.getMetadata()).thenReturn(metadata);
        when(delegate.getTransactionIsolationLevel()).thenReturn(IsolationLevel.READ_COMMITTED);
        when(delegate.releaseSavepoint("s")).thenReturn(Mono.empty());
        when(delegate.rollbackTransaction()).thenReturn(Mono.empty());
        when(delegate.rollbackTransactionToSavepoint("s")).thenReturn(Mono.empty());
        when(delegate.setAutoCommit(false)).thenReturn(Mono.empty());
        when(delegate.setLockWaitTimeout(timeout)).thenReturn(Mono.empty());
        when(delegate.setStatementTimeout(timeout)).thenReturn(Mono.empty());
        when(delegate.setTransactionIsolationLevel(IsolationLevel.SERIALIZABLE)).thenReturn(Mono.empty());

        // Act
        when(delegate.validate(ValidationDepth.LOCAL)).thenReturn(Mono.just(true));

        // Assert
        assertThat(connection.commitTransaction()).isNotNull();
        assertThat(((io.r2dbc.spi.Wrapped<?>) connection.createBatch()).unwrap()).isSameAs(batch);
        assertThat(connection.createSavepoint("s")).isNotNull();
        assertThat(((io.r2dbc.spi.Wrapped<?>) connection.createStatement("SELECT 1")).unwrap()).isSameAs(statement);
        assertThat(connection.isAutoCommit()).isTrue();
        assertThat(connection.getMetadata()).isSameAs(metadata);
        assertThat(connection.getTransactionIsolationLevel()).isEqualTo(IsolationLevel.READ_COMMITTED);
        assertThat(connection.releaseSavepoint("s")).isNotNull();
        assertThat(connection.rollbackTransaction()).isNotNull();
        assertThat(connection.rollbackTransactionToSavepoint("s")).isNotNull();
        assertThat(connection.setAutoCommit(false)).isNotNull();
        assertThat(connection.setLockWaitTimeout(timeout)).isNotNull();
        assertThat(connection.setStatementTimeout(timeout)).isNotNull();
        assertThat(connection.setTransactionIsolationLevel(IsolationLevel.SERIALIZABLE)).isNotNull();
        StepVerifier.create(connection.validate(ValidationDepth.LOCAL)).expectNext(true).verifyComplete();
        assertThat(connection.unwrap()).isSameAs(delegate);
    }

    // B1
    @Test
    void execute_otherTenantThanTheTransaction_failsWithoutReachingTheDelegate() {
        // Arrange
        Statement setLocal = mock(Statement.class);
        Statement business = mock(Statement.class);
        Result result = mock(Result.class);
        when(delegate.beginTransaction()).thenReturn(Mono.empty());
        when(delegate.createStatement(anyString())).thenReturn(setLocal);
        when(delegate.createStatement("SELECT 1")).thenReturn(business);
        when(setLocal.execute()).thenAnswer(invocation -> Flux.just(result));
        when(result.getRowsUpdated()).thenReturn(Mono.just(0L));
        when(delegate.commitTransaction()).thenReturn(Mono.empty());

        // Act & Assert
        StepVerifier.create(TenantReactiveContext.runWithTenant("acme", Mono.from(connection.beginTransaction())))
                .verifyComplete();
        StepVerifier.create(TenantReactiveContext.runWithTenant("other",
                        Flux.from(connection.createStatement("SELECT 1").execute()).then()))
                .expectErrorSatisfies(e -> assertThat(e).isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("'acme'").hasMessageContaining("'other'"))
                .verify();
        verify(business, never()).execute();

        // After the commit there is no open transaction: nothing is checked any more.
        when(business.execute()).thenAnswer(invocation -> Flux.just(result));
        StepVerifier.create(Mono.from(connection.commitTransaction())).verifyComplete();
        StepVerifier.create(TenantReactiveContext.runWithTenant("other",
                        Flux.from(connection.createStatement("SELECT 1").execute()).then()))
                .verifyComplete();
    }

    @Test
    void createStatement_fluentCalls_goToTheDelegateAndReturnTheWrapper() {
        // Arrange
        Statement statement = mock(Statement.class);
        Batch batch = mock(Batch.class);
        Result result = mock(Result.class);
        when(delegate.createStatement("SELECT $1")).thenReturn(statement);
        when(delegate.createBatch()).thenReturn(batch);
        when(batch.execute()).thenAnswer(invocation -> Flux.just(result));

        // Act
        Statement wrapped = connection.createStatement("SELECT $1");

        // Assert
        assertThat(wrapped.bind(0, "x")).isSameAs(wrapped);
        assertThat(wrapped.bind("$1", "x")).isSameAs(wrapped);
        assertThat(wrapped.bindNull(0, String.class)).isSameAs(wrapped);
        assertThat(wrapped.bindNull("$1", String.class)).isSameAs(wrapped);
        assertThat(wrapped.add()).isSameAs(wrapped);
        assertThat(wrapped.returnGeneratedValues("id")).isSameAs(wrapped);
        assertThat(wrapped.fetchSize(10)).isSameAs(wrapped);
        verify(statement).bind(0, "x");
        verify(statement).bind("$1", "x");
        verify(statement).bindNull(0, String.class);
        verify(statement).bindNull("$1", String.class);
        verify(statement).add();
        verify(statement).returnGeneratedValues("id");
        verify(statement).fetchSize(10);

        Batch wrappedBatch = connection.createBatch();
        assertThat(wrappedBatch.add("SELECT 1")).isSameAs(wrappedBatch);
        verify(batch).add("SELECT 1");
        StepVerifier.create(Flux.from(wrappedBatch.execute()).cast(Result.class)).expectNext(result).verifyComplete();
    }

    @Test
    void rollbackTransaction_openTransaction_endsTheTenantCheck() {
        // Arrange
        Statement setLocal = mock(Statement.class);
        Statement business = mock(Statement.class);
        Result result = mock(Result.class);
        when(delegate.beginTransaction()).thenReturn(Mono.empty());
        when(delegate.createStatement(anyString())).thenReturn(setLocal);
        when(delegate.createStatement("SELECT 1")).thenReturn(business);
        when(setLocal.execute()).thenAnswer(invocation -> Flux.just(result));
        when(business.execute()).thenAnswer(invocation -> Flux.just(result));
        when(result.getRowsUpdated()).thenReturn(Mono.just(0L));
        when(delegate.rollbackTransaction()).thenReturn(Mono.empty());

        // Act & Assert
        StepVerifier.create(Mono.from(connection.beginTransaction())).verifyComplete();
        StepVerifier.create(Mono.from(connection.rollbackTransaction())).verifyComplete();

        StepVerifier.create(TenantReactiveContext.runWithTenant("acme",
                        Flux.from(connection.createStatement("SELECT 1").execute()).then()))
                .verifyComplete();
    }

    @Test
    void create_pool_wrapsConnectionsAndDisposesThePool() {
        // Arrange
        ConnectionFactory pool = mock(ConnectionFactory.class, org.mockito.Mockito.withSettings()
                .extraInterfaces(Disposable.class));
        ConnectionFactoryMetadata metadata = mock(ConnectionFactoryMetadata.class);
        Connection physical = mock(Connection.class);
        when(pool.getMetadata()).thenReturn(metadata);
        org.mockito.Mockito.doReturn(Mono.just(physical)).when(pool).create();
        TenantAwareConnectionFactory factory = new TenantAwareConnectionFactory(pool, tenancy());

        // Act & Assert
        StepVerifier.create(Mono.from(factory.create()))
                .assertNext(created -> assertThat(created).isInstanceOf(TenantAwareConnection.class))
                .verifyComplete();
        assertThat(factory.getMetadata()).isSameAs(metadata);
        assertThat(factory.unwrap()).isSameAs(pool);
        factory.close();
        verify((Disposable) pool).dispose();
    }

    @Test
    void current_contextWithOrWithoutTenant_returnsTheTenantOrEmpty() {
        // Act & Assert
        StepVerifier.create(TenantReactiveContext.runWithTenant("acme", TenantReactiveContext.current()))
                .expectNext("acme")
                .verifyComplete();
        StepVerifier.create(TenantReactiveContext.current()).verifyComplete();
        StepVerifier.create(TenantReactiveContext.current().contextWrite(context -> context.put("tenantDomain", 42)))
                .verifyComplete();
    }

    private static EudistackTenancyProperties tenancy() {
        EudistackTenancyProperties tenancy = new EudistackTenancyProperties();
        tenancy.setSchemaSuffix("_flux");
        return tenancy;
    }
}
