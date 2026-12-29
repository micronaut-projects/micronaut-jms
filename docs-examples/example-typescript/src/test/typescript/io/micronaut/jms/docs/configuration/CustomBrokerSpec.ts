import { Property } from "java:io.micronaut.context.annotation";
import { JMSConnectionPool, PooledConnection } from "java:io.micronaut.jms.pool";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject, Named } from "java:jakarta.inject";
import { XAConnection } from "java:jakarta.jms";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
@Property({ name: "spec.name", value: "CustomBrokerSpec" })
export class CustomBrokerSpec {
    @Inject @Named("activeMQXAConnectionFactory") private readonly connectionPool!: JMSConnectionPool;

    @Test
    testCustomBroker(): void {
        const connection = this.connectionPool.createConnection();
        try {
            Assertions.assertTrue(connection instanceof PooledConnection && connection.get() instanceof XAConnection);
        } finally {
            connection.close();
        }
    }
}
