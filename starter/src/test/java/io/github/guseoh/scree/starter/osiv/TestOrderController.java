package io.github.guseoh.scree.starter.osiv;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class TestOrderController {
    private final TestOrderService service;

    public TestOrderController(TestOrderService service) {
        this.service = service;
    }

    @GetMapping("/orders/{id}/osiv-lazy")
    public String osivLazy(@PathVariable("id") Long id,
                           @RequestParam(name = "delayMs", defaultValue = "0") long delayMs)
            throws InterruptedException {
        TestOrder order = service.loadOrderOnly(id);
        if (delayMs > 0) {
            Thread.sleep(delayMs);
        }
        return String.valueOf(order.getItems().size());
    }

    @GetMapping("/orders/{id}/fetch-join")
    public String fetchJoin(@PathVariable("id") Long id,
                            @RequestParam(name = "delayMs", defaultValue = "0") long delayMs)
            throws InterruptedException {
        int count = service.loadOrderWithItemsCount(id);
        if (delayMs > 0) {
            Thread.sleep(delayMs);
        }
        return String.valueOf(count);
    }

    @PostMapping("/orders/{id}/status")
    public String updateStatus(@PathVariable("id") Long id, @RequestBody String status) {
        service.updateStatus(id, status);
        return status;
    }

    @PostMapping("/orders/{id}/requires-new")
    public String updateRequiresNew(@PathVariable("id") Long id, @RequestBody String status) {
        service.updateWithRequiresNew(id, status);
        return status;
    }

    @GetMapping("/orders/n-plus-one")
    public String nPlusOne() {
        return String.valueOf(service.countAllItemsNPlusOne());
    }

    @GetMapping("/orders/fetch-join-all")
    public String fetchJoinAll() {
        return String.valueOf(service.countAllItemsFetchJoin());
    }

    @GetMapping("/orders/{id}/io-in-tx")
    public String ioInTx(@PathVariable("id") Long id,
                         @RequestParam(name = "delayMs", defaultValue = "50") long delayMs)
            throws InterruptedException {
        return service.simulateExternalIoInsideTx(id, delayMs);
    }

    @GetMapping("/orders/{id}/io-out-tx")
    public String ioOutTx(@PathVariable("id") Long id,
                          @RequestParam(name = "delayMs", defaultValue = "50") long delayMs)
            throws InterruptedException {
        TestOrder order = service.loadOrderOnly(id);
        if (delayMs > 0) {
            Thread.sleep(delayMs);
        }
        return order.getStatus();
    }
}
