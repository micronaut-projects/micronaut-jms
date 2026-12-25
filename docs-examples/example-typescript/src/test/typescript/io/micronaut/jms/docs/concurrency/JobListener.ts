import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { OneObject } from "java:io.micronaut.context.typescript";
import { ActiveMqClassicConfiguration } from "java:io.micronaut.jms.activemq.classic.configuration";
import { JMSListener, Queue } from "java:io.micronaut.jms.annotations";
import { MessageBody } from "java:io.micronaut.messaging.annotation";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { Thread } from "java:java.lang";
import { Session } from "java:jakarta.jms";
import { JobLog } from "./JobLog";
// end::imports[]

@Requires({ property: "spec.name", value: "ConcurrencySpec" })
// tag::clazz[]
@JMSListener(ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME)
export class JobListener {

    constructor(private readonly log: JobLog) {
    }

    @Queue({ value: "jobs", consumers: 3 }) // <1>
    @ExecuteOn(TaskExecutors.BLOCKING)
    process(@MessageBody job: string, session: Session): void {
        Thread.sleep(50);
        this.log.processedOn(session); // <2>
    }
}
// end::clazz[]
