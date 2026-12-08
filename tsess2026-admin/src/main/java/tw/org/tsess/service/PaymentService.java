package tw.org.tsess.service;

import java.util.Collection;
import java.util.List;
import java.util.Map;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.IService;

import tw.org.tsess.pojo.DTO.ECPayDTO.ECPayResponseDTO;
import tw.org.tsess.pojo.DTO.putEntityDTO.PutPaymentDTO;
import tw.org.tsess.pojo.entity.Payment;

public interface PaymentService extends IService<Payment> {

	Payment getPayment(Long paymentId);

	List<Payment> getPaymentList();

	IPage<Payment> getPaymentPage(Page<Payment> pageable);
	
	Payment addPayment(ECPayResponseDTO ECPayResponseDTO);

	void updatePayment(PutPaymentDTO putPaymentDTO);

	void deletePayment(Long paymentId);

	/**
	 * 依訂單ID查詢付款紀錄, 取交易成功 (rtn_code = 1) 且付款日期最新的一筆<br>
	 * 查無 (例如人工確認收款, 沒有走綠界) 時回傳 null
	 *
	 * @param ordersId
	 * @return
	 */
	Payment getLatestSuccessPaymentByOrdersId(Long ordersId);

	/**
	 * 依一批訂單ID查詢付款紀錄, 每張訂單只保留交易成功 (rtn_code = 1) 且付款日期最新的一筆<br>
	 * 給Excel匯出這類需要大量對帳的場合使用, 避免逐筆查詢造成 N+1
	 *
	 * @param ordersIds
	 * @return 以 ordersId 為key , Payment 為value 的Map對象 ; 查無金流紀錄的訂單不會出現在Map中
	 */
	Map<Long, Payment> getLatestSuccessPaymentMapByOrdersIds(Collection<Long> ordersIds);

	void deletePaymentList(List<Long> paymentIds);

}
