package io.github.guseoh.scree.testbed.jpa;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/jpa/orders")
public class OrderController {
    private final OrderService service;

    public OrderController(OrderService service) {
        this.service = service;
    }

    @GetMapping("/{id}/osiv-lazy")
    public String osivLazy(@PathVariable("id") Long id,
                           @RequestParam(name = "delayMs", defaultValue = "0") long delayMs)
            throws InterruptedException {
        CustomerOrder order = service.findOrder(id);
        if (delayMs > 0) {
            Thread.sleep(delayMs);
        }
        return String.valueOf(order.getItems().size());
    }

    @GetMapping("/{id}/fetch-join")
    public String fetchJoin(@PathVariable("id") Long id,
                            @RequestParam(name = "delayMs", defaultValue = "0") long delayMs)
            throws InterruptedException {
        int count = service.countItemsWithFetchJoin(id);
        if (delayMs > 0) {
            Thread.sleep(delayMs);
        }
        return String.valueOf(count);
    }

    @PostMapping("/{id}/status")
    public String updateStatus(@PathVariable("id") Long id, @RequestBody String status) {
        service.updateStatus(id, status);
        return status;
    }

    @PostMapping("/{id}/requires-new")
    public String updateRequiresNew(@PathVariable("id") Long id, @RequestBody String status) {
        service.updateWithRequiresNew(id, status);
        return status;
    }

    @GetMapping("/n-plus-one")
    public String nPlusOne() {
        return String.valueOf(service.countAllItemsWithNPlusOne());
    }

    @GetMapping("/fetch-join-all")
    public String fetchJoinAll() {
        return String.valueOf(service.countAllItemsWithFetchJoin());
    }

    @GetMapping("/{id}/io-in-tx")
    public String ioInTx(@PathVariable("id") Long id,
                         @RequestParam(name = "delayMs", defaultValue = "50") long delayMs)
            throws InterruptedException {
        return service.simulateExternalIoInsideTx(id, delayMs);
    }

    @GetMapping("/{id}/io-out-tx")
    public String ioOutTx(@PathVariable("id") Long id,
                          @RequestParam(name = "delayMs", defaultValue = "50") long delayMs)
            throws InterruptedException {
        CustomerOrder order = service.findOrder(id);
        if (delayMs > 0) {
            Thread.sleep(delayMs);
        }
        return order.getStatus();
    }
}
