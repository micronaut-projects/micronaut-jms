package io.micronaut.jms.docs.producer

import io.micronaut.jms.docs.AbstractJmsSpec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.reactivestreams.{Publisher, Subscriber, Subscription}

import java.util.concurrent.CompletableFuture

class AsyncProducerSpec extends AbstractJmsSpec:

  @Test
  def producerMethodsCanReturnAFutureOrAPublisher(): Unit =
    val producer = applicationContext.getBean(classOf[ReceiptProducer])

    // A publisher sends once subscribed, so its receipt comes last
    val publisher = producer.sendReactive("receipt 2")
    producer.sendAsync("receipt 1").join()
    complete(publisher).join()

    assertEquals(Seq("receipt 1", "receipt 2"), receive("receipts", 2)(_.getBody(classOf[String])))

  private def complete(publisher: Publisher[Void]): CompletableFuture[Void] =
    val completed = CompletableFuture[Void]()
    publisher.subscribe(new Subscriber[Void]:
      override def onSubscribe(subscription: Subscription): Unit = subscription.request(1)
      override def onNext(item: Void): Unit = ()
      override def onError(throwable: Throwable): Unit = completed.completeExceptionally(throwable)
      override def onComplete(): Unit = completed.complete(null)
    )
    completed
