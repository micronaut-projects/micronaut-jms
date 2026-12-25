import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { ActiveMqClassicConfiguration } from "java:io.micronaut.jms.activemq.classic.configuration";
import { JMSProducer, Queue } from "java:io.micronaut.jms.annotations";
import { MessageBody } from "java:io.micronaut.messaging.annotation";
import { provided } from "micronaut";
// end::imports[]

@Requires({ property: "spec.name", value: "ConcurrencySpec" })
// tag::clazz[]
@JMSProducer(ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME)
export abstract class JobProducer {

    @Queue({ value: "jobs", transacted: true }) // <1>
    submit(@MessageBody job: string): Promise<void> { return provided(); }
}
// end::clazz[]
