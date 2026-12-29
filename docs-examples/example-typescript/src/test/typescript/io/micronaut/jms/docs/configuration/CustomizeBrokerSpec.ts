import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { ActiveMQConnectionFactory } from "java:org.apache.activemq";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
@Property({ name: "spec.name", value: "CustomizeBrokerSpec" })
export class CustomizeBrokerSpec {
    @Inject private readonly connectionFactory!: ActiveMQConnectionFactory;

    @Test
    testCustomizeBroker(): void {
        Assertions.assertTrue(this.connectionFactory.isUseAsyncSend());
    }
}
