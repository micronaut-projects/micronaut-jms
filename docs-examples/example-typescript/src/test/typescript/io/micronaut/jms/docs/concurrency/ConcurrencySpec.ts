import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { eventually } from "../Eventually";
import { JobProducer } from "./JobProducer";
import { JobLog } from "./JobLog";

@MicronautTest
@Property({ name: "spec.name", value: "ConcurrencySpec" })
export class ConcurrencySpec {
    @Inject private readonly producer!: JobProducer;

    @Inject private readonly log!: JobLog;

    @Test
    async testJobsAreHandledByThreeConsumers(): Promise<void> {
        await Promise.all(Array.from({ length: 30 }, (_, i) => this.producer.submit(`job-${i}`)));

        await eventually(() => this.log.processed === 30);
        Assertions.assertEquals(3, this.log.sessions.size);
    }
}
