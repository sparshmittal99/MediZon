package com.medizon.service;

import com.medizon.domain.*;
import com.medizon.payment.Gateway;
import com.medizon.payment.MediZonUpiGateway;
import com.medizon.payment.PaymentGateway;
import com.medizon.payment.PaymentGateways;
import com.medizon.payment.RazorpayGateway;
import com.medizon.repository.CheckoutPaymentRepository;
import com.medizon.repository.OrderRepository;
import com.medizon.repository.UserRepository;
import com.medizon.repository.WalletTransactionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Money added to MediZon Money: only what was paid, only once, and never without a confirmed payment. */
class WalletTopUpTest {

    private final PaymentGateways gateways = mock(PaymentGateways.class);
    private final PaymentGateway gateway = mock(PaymentGateway.class);
    private final CheckoutPaymentRepository payments = mock(CheckoutPaymentRepository.class);
    private final OrderService orderService = mock(OrderService.class);
    private final OrderSettingsService settings = mock(OrderSettingsService.class);
    private final WalletTransactionRepository ledger = mock(WalletTransactionRepository.class);
    private final WalletService wallet = spy(new WalletService(ledger, mock(UserRepository.class)));
    private final PaymentService service = new PaymentService(gateways, mock(RazorpayGateway.class), mock(MediZonUpiGateway.class),
            payments, mock(OrderRepository.class), orderService, mock(NotificationService.class), settings, mock(StockHoldService.class), wallet);

    private final User user = new User();
    private final CheckoutPayment payment = new CheckoutPayment();

    @BeforeEach
    void setUp() {
        user.setId(7L);
        payment.setId(1L);
        payment.setUser(user);
        payment.setGateway(Gateway.RAZORPAY);
        payment.setGatewayOrderId("order_TOP");
        payment.setMethod(PaymentMethod.CARD);
        payment.setWalletTopUp(true);
        payment.setAmount(new BigDecimal("511.80"));
        payment.setPaymentFee(new BigDecimal("11.80"));
        when(gateways.get(any())).thenReturn(gateway);
        when(gateways.forMethod(any())).thenReturn(Optional.of(gateway));
        when(gateway.id()).thenReturn(Gateway.RAZORPAY);
        when(gateway.createOrder(anyLong(), any())).thenReturn("order_NEW");
        when(settings.paymentCharge(any())).thenReturn(new OrderSettingsService.PaymentCharge(new BigDecimal("11.80"), new BigDecimal("18")));
        when(payments.findWithUserByGatewayOrderId("order_TOP")).thenReturn(Optional.of(payment));
        when(payments.findById(1L)).thenReturn(Optional.of(payment));
        when(payments.moveStatus(eq(1L), eq(CheckoutPayment.Status.CREATED), eq(CheckoutPayment.Status.PLACING))).thenReturn(1);
        when(ledger.balance(any())).thenReturn(BigDecimal.ZERO);
        when(ledger.save(any())).thenAnswer(i -> i.getArgument(0));
        when(ledger.findByGatewayOrderId(any())).thenReturn(Optional.empty());
    }

    private void paid(long paise) {
        when(gateway.findPaid("order_TOP")).thenReturn(Optional.of(new PaymentGateway.Paid("pay_1", "order_TOP", paise, PaymentMethod.CARD)));
    }

    @Test
    void aPaidTopUpIsCreditedWithoutTheChargeAndPlacesNoOrder() {
        paid(51180);
        service.onGatewayPaid("order_TOP");   // the webhook: no browser needed

        ArgumentCaptor<WalletTransaction> t = ArgumentCaptor.forClass(WalletTransaction.class);
        verify(ledger, atLeastOnce()).save(t.capture());
        assertThat(t.getValue().getAmount()).isEqualByComparingTo("500");
        assertThat(t.getValue().getGatewayOrderId()).isEqualTo("order_TOP");
        assertThat(payment.getStatus()).isEqualTo(CheckoutPayment.Status.PLACED);
        assertThat(service.check(user, "order_TOP").placed().redirect()).isEqualTo("/wallet");
        verifyNoInteractions(orderService);
    }

    @Test
    void aPaymentAlreadyCreditedIsNotCreditedAgain() {
        // Credited, but the app stopped before the payment was marked: the check finishes it, adding nothing
        paid(51180);
        when(ledger.findByGatewayOrderId("order_TOP")).thenReturn(Optional.of(new WalletTransaction()));
        service.onGatewayPaid("order_TOP");

        verify(ledger, never()).save(any());
        verify(gateway, never()).refund(any(), any(), anyLong(), any());
        assertThat(payment.getStatus()).isEqualTo(CheckoutPayment.Status.PLACED);
    }

    @Test
    void nothingIsAddedWhileUnpaid() {
        when(gateway.findPaid("order_TOP")).thenReturn(Optional.empty());
        assertThat(service.check(user, "order_TOP").state()).isEqualTo("UNPAID");
        verify(ledger, never()).save(any());
    }

    @Test
    void aPaymentOfAnotherAmountIsRefundedNotAdded() {
        paid(100);
        when(gateway.refund(any(), any(), anyLong(), any())).thenReturn("rfnd_1");
        assertThat(service.check(user, "order_TOP").state()).isEqualTo("REFUNDED");
        verify(gateway).refund("order_TOP", "pay_1", 100, "Money couldn't be added");
        verify(ledger, never()).save(any());
    }

    @Test
    void aClosedAccountIsRefunded() {
        user.setEnabled(false);
        paid(51180);
        when(gateway.refund(any(), any(), anyLong(), any())).thenReturn("rfnd_1");
        assertThat(service.check(user, "order_TOP").state()).isEqualTo("REFUNDED");
        verify(ledger, never()).save(any());
    }

    @Test
    void openingChargesTheAmountPlusTheCharge() {
        PaymentService.Opened o = service.openTopUp(user, new BigDecimal("500"), PaymentMethod.CARD);
        assertThat(o.amount()).isEqualTo(51180);
        verify(payments).save(argThat(p -> p.isWalletTopUp() && p.getAmount().compareTo(new BigDecimal("511.80")) == 0));
        verify(ledger, never()).save(any());
    }

    @Test
    void amountsOutsideTheLimitsAndPayOnDeliveryAreRefused() {
        for (String bad : List.of("0", "9", "10001", "-50", "50.50")) {
            assertThatThrownBy(() -> service.openTopUp(user, new BigDecimal(bad), PaymentMethod.CARD)).isInstanceOf(BusinessException.class);
        }
        assertThatThrownBy(() -> service.openTopUp(user, null, PaymentMethod.CARD)).isInstanceOf(BusinessException.class);
        when(ledger.balance(any())).thenReturn(new BigDecimal("49900"));
        assertThatThrownBy(() -> service.openTopUp(user, new BigDecimal("500"), PaymentMethod.CARD)).hasMessageContaining("can hold up to");
        when(gateways.forMethod(PaymentMethod.COD)).thenReturn(Optional.empty());
        when(ledger.balance(any())).thenReturn(BigDecimal.ZERO);
        assertThatThrownBy(() -> service.openTopUp(user, new BigDecimal("500"), PaymentMethod.COD)).hasMessageContaining("Pay on delivery");
        verify(gateway, never()).createOrder(anyLong(), any());
    }
}
