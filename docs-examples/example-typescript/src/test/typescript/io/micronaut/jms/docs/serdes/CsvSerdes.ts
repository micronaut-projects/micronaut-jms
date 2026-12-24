import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { Deserializer, Serializer } from "java:io.micronaut.jms.serdes";
import { MessagingException } from "java:io.micronaut.messaging.exceptions";
import { Named, Singleton } from "java:jakarta.inject";
import { Message, Session, TextMessage } from "java:jakarta.jms";
import { Arrays } from "java:java.util";
import type { JavaClass } from "micronaut";
// end::imports[]

@Requires({ property: "spec.name", value: "SerdesSpec" })
// tag::clazz[]
@Singleton
@Named("csv") // <1>
export class CsvSerdes implements Serializer, Deserializer.Required {

    serialize(session: Session, body: any): Message {
        return session.createTextMessage([...body].join(","));
    }

    deserialize(message: Message, type: JavaClass): any {
        if (!(message instanceof TextMessage)) {
            throw new MessagingException("Not a text message");
        }
        return Arrays.asList(...message.getText().split(","));
    }
}
// end::clazz[]
