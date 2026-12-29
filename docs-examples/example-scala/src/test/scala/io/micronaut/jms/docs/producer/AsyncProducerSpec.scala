package io.micronaut.jms.docs.producer

import io.micronaut.jms.docs.AbstractJmsSpec
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.reactivestreams.{Publisher, Subscriber, Subscription}

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit.SECONDS
import scala.jdk.CollectionConverters.*

class AsyncProducerSpec extends AbstractJmsSpec:

  @Test
  def producerMethodsCanReturnAFutureOrAPublisher(): Unit =
    val producer = applicationContext.getBean(classOf[ReceiptProducer])
    val listener = applicationContext.getBean(classOf[ReceiptListener])

    producer.sendAsync("receipt 1").get(20, SECONDS)
    val publisher = producer.sendReactive("receipt 2")
    Thread.sleep(500)
    assertFalse(listener.received.contains("receipt 2"), "a publisher sends once subscribed")
    complete(publisher).get(20, SECONDS)

    await().atMost(20, SECONDS).until(() => listener.received.asScala.toSet == Set("receipt 1", "receipt 2"))

  private def complete(publisher: Publisher[Void]): CompletableFuture[Void] =
    val completed = CompletableFuture[Void]()
    publisher.subscribe(new Subscriber[Void]:
      override def onSubscribe(subscription: Subscription): Unit = subscription.request(1)
      override def onNext(item: Void): Unit = ()
      override def onError(throwable: Throwable): Unit = completed.completeExceptionally(throwable)
      override def onComplete(): Unit = completed.complete(null)
    )
    completed
