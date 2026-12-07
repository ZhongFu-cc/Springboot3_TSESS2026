package tw.org.tsess.manager;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.apache.commons.lang3.StringUtils;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.sf.jasperreports.engine.JREmptyDataSource;
import net.sf.jasperreports.engine.JRException;
import net.sf.jasperreports.engine.JasperExportManager;
import net.sf.jasperreports.engine.JasperFillManager;
import net.sf.jasperreports.engine.JasperPrint;
import net.sf.jasperreports.engine.JasperReport;
import net.sf.jasperreports.engine.util.JRLoader;
import tw.org.tsess.constants.OrderConstants;
import tw.org.tsess.enums.OrderStatusEnum;
import tw.org.tsess.exception.MemberException;
import tw.org.tsess.pojo.BO.MembershipDueYearBO;
import tw.org.tsess.pojo.BO.ReceiptBO;
import tw.org.tsess.pojo.entity.Attendees;
import tw.org.tsess.pojo.entity.Member;
import tw.org.tsess.pojo.entity.MembershipFeeDue;
import tw.org.tsess.pojo.entity.Orders;
import tw.org.tsess.pojo.entity.OrdersItem;
import tw.org.tsess.pojo.entity.Payment;
import tw.org.tsess.service.AttendeesService;
import tw.org.tsess.service.MemberService;
import tw.org.tsess.service.MembershipFeeDueService;
import tw.org.tsess.service.OrdersItemService;
import tw.org.tsess.service.OrdersService;
import tw.org.tsess.service.PaymentService;
import tw.org.tsess.utils.RocDateUtil;

/**
 * 學會收據 (存根聯 / 收執聯) 的產生<br>
 * 負責把 orders / orders_item 翻譯成收據上的每一個空格, 再交給 Jasper 套版輸出 PDF
 * <p>
 * 收據與 Invoice 的差別:<br>
 * 1. 收據是中文、新台幣, 不做匯率換算<br>
 * 2. 收據是逐「項目」分列 (報名費 / 常年會費), 不是逐筆明細列表, 所以沒有子報表<br>
 * 3. 收據的日期是民國年, 取訂單完成 (付款成功) 的日期
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class MemberReceiptManager {

	// 學會收據 Template Path
	private final String RECEIPT_TEMPLATE_PATH = "jasperTemplate/TSESS_invoice_Counterfoil.jasper";

	/**
	 * 收據底版圖的 classpath 位置<br>
	 * 模板的 $P{BG_IMAGE} 宣告成 String , 不是 InputStream , 所以這裡傳「位置字串」,
	 * Jasper 會依序以 檔案 → URL → classpath 去找, 打包成 jar 之後仍讀得到
	 */
	private final String RECEIPT_TEMPLATE_BG_PATH = "jasperTemplate/TSESS_Receipt_Customer-Copy.png";

	/**
	 * 存根聯的底版圖 classpath 位置<br>
	 * 批量開立 (學會留存用) 時使用 , 用法同 RECEIPT_TEMPLATE_BG_PATH , 傳位置字串給 $P{BG_IMAGE}
	 */
	private final String RECEIPT_COUNTERFOIL_BG_PATH = "jasperTemplate/TSESS_Receipt_Counterfoil.png";

	/**
	 * 收據流水號的前綴<br>
	 * 學會的收據本是 "E-" 開頭, 後面接流水號, 例如 E-5606
	 */
	private static final String RECEIPT_SERIAL_NO_PREFIX = "E-";

	/**
	 * 收據流水號的最小位數<br>
	 * 本屆由 5606 起編, 本來就是 4 位數, 這裡補零只是保險, 不會改變 5606 以後的呈現
	 */
	private static final String RECEIPT_SERIAL_NO_FORMAT = "%04d";

	private final MemberService memberService;
	private final AttendeesService attendeesService;
	private final OrdersService ordersService;
	private final OrdersItemService ordersItemService;
	private final MembershipFeeDueService membershipFeeDueService;
	private final PaymentService paymentService;

	/**
	 * 產生學會收據 PDF<br>
	 * 底版圖是整張 A4 的掃描圖 (存根聯 + 收執聯各半), 上下兩聯內容相同,
	 * 模板那邊同一組 $P{} 擺兩次即可, 這裡不需要為了兩聯多準備資料
	 *
	 * @param response
	 * @param memberId
	 * @throws IOException
	 */
	public void generateReceipt(HttpServletResponse response, Long memberId) throws IOException {

		// 1.引入收據的 Jasper文件(模板)
		Resource resource = new ClassPathResource(RECEIPT_TEMPLATE_PATH);
		InputStream mainInputStream = resource.getInputStream();

		// 2.透過response得到響應輸出流,不做設置直接響應
		ServletOutputStream outputStream = response.getOutputStream();

		// 3.準備資料,製作收據 PDF
		try {

			// 3-1 組出收據的全部欄位, key 即為模板的 $P{} 名稱
			Map<String, Object> parameters = this.buildReceiptParameters(memberId);

			// 3-2 底版圖片, 模板的 $P{BG_IMAGE} 是 String , 傳位置字串即可, 不是串流
			parameters.put("BG_IMAGE", RECEIPT_TEMPLATE_BG_PATH);

			/**
			 * 3-3 填充報表
			 *
			 * 務必!!要以三個參數來創建,儘管第三個參數數據源為空,不填寫編譯時也不會報錯,但最終PDF數據都會為空
			 * 第一個參數為: 文件輸入流 InputStream , 準確來說是 主報表 .jasper文件
			 * 第二個參數為: Map對象 向模板中輸入的參數 $P{} ,
			 * 通常是String、InputStream、List、Set這類的,SubReport常搭配List、Set使用
			 * 第三個參數為: JasperDataSource 數據源(和Mysql數據源不同,這代表的是要填入的數據) , $F{}
			 * 收據全部欄位都走 $P{} , 沒有逐筆明細, 所以用 JREmptyDataSource()
			 *
			 */
			JasperPrint print = JasperFillManager.fillReport(mainInputStream, parameters, new JREmptyDataSource());

			// 3-4.將JasperPrint以PDF形式輸出
			// 透過JasperExportManager工具類使用exportReportToPdfStream
			// 傳遞第一個參數JasperPrint對象
			// 傳遞第二個參數outputStream
			JasperExportManager.exportReportToPdfStream(print, outputStream);

		} catch (JRException e) {
			log.error(e.getMessage());
			e.printStackTrace();

		} finally {
			// 最終關閉這個響應輸出流 , 以及輸入流
			outputStream.close();
			mainInputStream.close();
		}

	}

	/**
	 * 組出一張收據所需的全部資料<br>
	 * 以會員的「註冊費訂單」為來源, 未付款的訂單不給收據
	 *
	 * @param memberId
	 * @return
	 */
	public ReceiptBO buildReceipt(Long memberId) {

		// 1.拿到會員的註冊費訂單, 並確認已付款完成, 未付款不給收據
		Orders order = ordersService.getRegistrationOrderByMemberId(memberId);
		if (order == null) {
			throw new MemberException("查無此會員的註冊費訂單 , 不給予收據");
		}
		if (!OrderStatusEnum.PAYMENT_SUCCESS.getValue().equals(order.getStatus())) {
			throw new MemberException("會員尚未完成付款 , 不給予收據");
		}

		// 2.拿到會員本人資料
		Member member = memberService.getMember(memberId);

		// 3.拿到這張訂單的所有明細
		List<OrdersItem> ordersItemList = ordersItemService.getOrdersItemsByOrderId(order.getOrdersId());

		ReceiptBO receipt = new ReceiptBO();
		receipt.setOrdersId(order.getOrdersId());

		// 4.收據號碼取自與會者資料, 由學會用 Excel 模板批量匯入,
		// 還沒匯入的人這格會留白
		Attendees attendees = attendeesService.getAttendeesByMemberId(memberId);

		receipt.setReceiptNo(attendees == null ? null : StringUtils.trimToNull(attendees.getReceiptNo()));

		// 4-1.收據流水號取自與會者的流水序號 (attendees.sequence_no), 加上 "E-" 前綴,
		// 本屆由 5606 起編, 之後新增的與會者會沿用 MAX(sequence_no) + 1 往下加;
		// 尚未進入與會者表 (未繳費) 的人拿不到收據, 這裡理論上不會是 null , 仍然留白處理
		receipt.setSequenceNo(attendees == null ? null : attendees.getSequenceNo());
		receipt.setSerialNo(this.toReceiptSerialNo(receipt.getSequenceNo()));

		// 5.繳款人姓名, 收據是中文版面, 優先用中文姓名, 外籍會員沒有中文名才退回英文姓名
		receipt.setPayerName(this.resolvePayerName(member));

		// 6.會員編號取自學會匯入的常年會費欠繳名單, 系統的 member table 本身沒有這個欄位
		MembershipFeeDue membershipFeeDue = membershipFeeDueService.getByIdCard(member.getIdCard());
		receipt.setMemberNo(membershipFeeDue == null ? null : membershipFeeDue.getMemberNo());

		// 7.統一編號 與 收據抬頭, 會員報名時自行填寫, 沒填就留白
		receipt.setTaxId(StringUtils.trimToNull(member.getTaxId()));
		receipt.setReceiptTitle(StringUtils.trimToNull(member.getReceipt()));

		// 8.課程/活動報名費, 個人報名與團體報名的明細都算在這一列
		receipt.setRegistrationFee(this.sumRegistrationFee(ordersItemList));

		// 9.常年會費, 逐年一筆, 收據上的「____年度常年會費」只有一格,
		// 因此同時給「逐年明細」與「年度字串 + 總額」, 模板要列幾行自己決定
		List<MembershipDueYearBO> membershipDueYears = this.resolveMembershipDueYears(ordersItemList);
		receipt.setMembershipDueYears(membershipDueYears);
		receipt.setMembershipDueYearText(this.toMembershipDueYearText(membershipDueYears));
		receipt.setMembershipDueAmount(this.sumMembershipDue(membershipDueYears));

		// 10.共計, 一律由全部明細的小計加總, 不直接讀 orders.total_amount,
		// 注意這是「整張訂單」的總額, 若日後出現報名費與常年會費以外的品項,
		// 收據上沒有欄位可放, 但仍然會被算進共計裡
		BigDecimal totalAmount = this.sumSubtotal(ordersItemList);
		receipt.setTotalAmount(totalAmount == null ? BigDecimal.ZERO : totalAmount);

		// 11.訂單完成日期 → 中華民國 XXX 年 XX 月 XX 日 , 年月日各自一格
		LocalDate paidDate = this.resolvePaidDate(order);
		receipt.setPaidDate(paidDate);

		String[] rocDateParts = RocDateUtil.splitRocDate(paidDate);
		receipt.setPaidRocYear(rocDateParts[0]);
		receipt.setPaidMonth(rocDateParts[1]);
		receipt.setPaidDay(rocDateParts[2]);

		return receipt;
	}

	/**
	 * 收據的 Jasper 參數 Map<br>
	 * key 就是模板裡的 $P{} 名稱, 一律大寫底線, 模板只要宣告同名參數即可,
	 * 不需要資料源 (用 JREmptyDataSource)
	 * <p>
	 * 可用的 key:<br>
	 * RECEIPT_NO / SERIAL_NO / PAYER_NAME / MEMBER_NO / TAX_ID<br>
	 * REGISTRATION_FEE / MEMBERSHIP_DUE_YEAR_TEXT / MEMBERSHIP_DUE_AMOUNT /
	 * TOTAL_AMOUNT<br>
	 * PAID_ROC_YEAR / PAID_MONTH / PAID_DAY
	 * <p>
	 * 收據上沒有「入會費」「其他 (Other)」「逐年常年會費」的位置, 因此不提供對應參數,
	 * 多年度一律併成 MEMBERSHIP_DUE_YEAR_TEXT 一格;<br>
	 * 日期是年月日三個獨立空格, 底版上「中華民國」四個字已經印好, 不需要整串的參數
	 * <p>
	 * 底版圖 BG 與子報表 SUB_REPORT 是 InputStream , 由產生 PDF 的方法自己 put ,
	 * 這裡不處理, 避免資料組裝跟串流開關混在一起
	 *
	 * @param memberId
	 * @return
	 */
	public Map<String, Object> buildReceiptParameters(Long memberId) {

		ReceiptBO receipt = this.buildReceipt(memberId);

		Map<String, Object> parameters = new HashMap<>();

		// 字串欄位一律以空字串代替 null , 模板的 textField 沒設 blankWhenNull 時,
		// 傳 null 會在收據上印出 "null" 四個字
		// 模板的 $P{RECEIPT_NO} 只是參數名還沿用舊的, 它的 textField 實際位置 (x=117 y=236)
		// 落在底版圖的「統一編號:」那條空格上, 所以這格要餵統編, 不是收據編號;
		// 模板另外宣告的 $P{TAX_ID} 沒有對應的 textField , 傳了也印不出來
		parameters.put("RECEIPT_NO", this.blankIfNull(receipt.getTaxId()));
		parameters.put("SERIAL_NO", this.blankIfNull(receipt.getSerialNo()));
		parameters.put("PAYER_NAME", this.blankIfNull(receipt.getPayerName()));
		parameters.put("MEMBER_NO", this.blankIfNull(receipt.getMemberNo()));
		parameters.put("TAX_ID", this.blankIfNull(receipt.getTaxId()));
		parameters.put("MEMBERSHIP_DUE_YEAR_TEXT", this.blankIfNull(receipt.getMembershipDueYearText()));

		// 金額一律去掉小數位, 收據上不印 .00
		parameters.put("REGISTRATION_FEE", this.toWholeAmount(receipt.getRegistrationFee()));
		parameters.put("MEMBERSHIP_DUE_AMOUNT", this.toWholeAmount(receipt.getMembershipDueAmount()));
		parameters.put("TOTAL_AMOUNT", this.toWholeAmount(receipt.getTotalAmount()));

		parameters.put("PAID_ROC_YEAR", this.blankIfNull(receipt.getPaidRocYear()));
		parameters.put("PAID_MONTH", this.blankIfNull(receipt.getPaidMonth()));
		parameters.put("PAID_DAY", this.blankIfNull(receipt.getPaidDay()));

		return parameters;
	}

	/**
	 * null 轉成空字串, 讓收據上該格留白而不是印出 "null"
	 *
	 * @param value
	 * @return
	 */
	private String blankIfNull(String value) {
		return value == null ? "" : value;
	}

	/**
	 * 與會者流水序號 → 收據流水號<br>
	 * 例如 5606 會得到 "E-5606" , 序號為 null 時回傳 null , 讓收據上該格留白
	 *
	 * @param sequenceNo
	 * @return
	 */
	private String toReceiptSerialNo(Integer sequenceNo) {
		return sequenceNo == null ? null
				: RECEIPT_SERIAL_NO_PREFIX + String.format(RECEIPT_SERIAL_NO_FORMAT, sequenceNo);
	}

	/**
	 * 金額去掉小數位<br>
	 * DB 的金額欄位是 decimal , 取出來會是 4000.00 , 收據上只要整數,
	 * 學會的費用都是整百整千, 不會有實際的小數, 這裡用四捨五入保險
	 * <p>
	 * 金額為 null 時回傳 null , 代表該項沒有費用, 模板需設 blankWhenNull 才不會印出 "null"
	 *
	 * @param amount
	 * @return
	 */
	private BigDecimal toWholeAmount(BigDecimal amount) {
		return amount == null ? null : amount.setScale(0, RoundingMode.HALF_UP);
	}

	/**
	 * 繳款人姓名<br>
	 * 收據是中文版面, 優先中文姓名, 沒有才用 firstName + lastName
	 *
	 * @param member
	 * @return
	 */
	private String resolvePayerName(Member member) {

		String chineseName = StringUtils.trimToEmpty(member.getChineseName());
		if (StringUtils.isNotBlank(chineseName)) {
			return chineseName;
		}

		return Stream.of(StringUtils.trimToEmpty(member.getFirstName()), StringUtils.trimToEmpty(member.getLastName()))
				.filter(StringUtils::isNotBlank)
				.collect(Collectors.joining(" "));
	}

	/**
	 * 課程/活動報名費, 只認 product_type 為 "Registration Fee" 的明細<br>
	 * 團體報名的 "Group Registration Fee" 不算在這一列<br>
	 * 訂單中沒有這類明細時回傳 null , 回 null 而不是 0 ,
	 * 是為了讓模板能判斷「這一列要不要打勾」
	 *
	 * @param ordersItemList
	 * @return
	 */
	private BigDecimal sumRegistrationFee(List<OrdersItem> ordersItemList) {
		return this.sumSubtotal(ordersItemList.stream()
				.filter(ordersItem -> OrderConstants.ITEMS_SUMMARY_REGISTRATION.equals(ordersItem.getProductType()))
				.toList());
	}

	/**
	 * 從訂單明細還原出補繳的各年度常年會費<br>
	 * 以 orders_item.product_type (例如 "常年會費 113") 解析年度, 只保留金額大於 0 的年度,
	 * 年度由小到大排序
	 *
	 * @param ordersItemList
	 * @return 沒有補繳時回傳空 List
	 */
	private List<MembershipDueYearBO> resolveMembershipDueYears(List<OrdersItem> ordersItemList) {

		List<MembershipDueYearBO> membershipDueYears = new ArrayList<>();

		for (OrdersItem ordersItem : ordersItemList) {

			Integer rocYear = OrderConstants.parseMembershipDueRocYear(ordersItem.getProductType());
			if (rocYear == null) {
				continue;
			}

			BigDecimal subtotal = ordersItem.getSubtotal();
			if (subtotal == null || subtotal.compareTo(BigDecimal.ZERO) <= 0) {
				continue;
			}

			membershipDueYears.add(new MembershipDueYearBO(rocYear, RocDateUtil.toAdYear(rocYear), subtotal));
		}

		membershipDueYears.sort((a, b) -> a.getRocYear().compareTo(b.getRocYear()));

		return membershipDueYears;
	}

	/**
	 * 常年會費的年度字串<br>
	 * 收據上「____年度常年會費」只有一格, 多個年度就以頓號相連, 例如 "113、114"
	 *
	 * @param membershipDueYears
	 * @return 沒有補繳時回傳空字串
	 */
	private String toMembershipDueYearText(List<MembershipDueYearBO> membershipDueYears) {
		return membershipDueYears.stream()
				.map(membershipDueYear -> String.valueOf(membershipDueYear.getRocYear()))
				.collect(Collectors.joining("、"));
	}

	/**
	 * 常年會費總額, 為各年度加總, 沒有補繳時回傳 null
	 *
	 * @param membershipDueYears
	 * @return
	 */
	private BigDecimal sumMembershipDue(List<MembershipDueYearBO> membershipDueYears) {

		if (membershipDueYears.isEmpty()) {
			return null;
		}

		return membershipDueYears.stream()
				.map(MembershipDueYearBO::getAmount)
				.filter(Objects::nonNull)
				.reduce(BigDecimal.ZERO, BigDecimal::add);
	}

	/**
	 * 明細小計加總, 清單為空時回傳 null<br>
	 * 回 null 的用意同 {@link #sumRegistrationFee(java.util.List)} , 讓模板判斷要不要印
	 *
	 * @param ordersItemList
	 * @return
	 */
	private BigDecimal sumSubtotal(List<OrdersItem> ordersItemList) {

		if (ordersItemList == null || ordersItemList.isEmpty()) {
			return null;
		}

		return ordersItemList.stream()
				.map(OrdersItem::getSubtotal)
				.filter(Objects::nonNull)
				.reduce(BigDecimal.ZERO, BigDecimal::add);
	}

	/**
	 * 訂單完成的日期<br>
	 * 1. 優先取綠界的付款日期 (payment.payment_date) , 這是真正的收款日<br>
	 * 2. 人工確認收款 (匯款) 沒有綠界紀錄, 退而用訂單最後修改時間, 也就是狀態被改成付款完成的時間<br>
	 * 3. 兩者都沒有才用訂單建立時間
	 *
	 * @param order
	 * @return
	 */
	private LocalDate resolvePaidDate(Orders order) {

		Payment payment = paymentService.getLatestSuccessPaymentByOrdersId(order.getOrdersId());
		if (payment != null && payment.getPaymentDate() != null) {
			return payment.getPaymentDate().toLocalDate();
		}

		if (order.getUpdateDate() != null) {
			return order.getUpdateDate().toLocalDate();
		}

		if (order.getCreateDate() != null) {
			return order.getCreateDate().toLocalDate();
		}

		log.warn("訂單 {} 無法取得完成日期 , 收據日期將留白", order.getOrdersId());
		return null;
	}

	/**
	 * 批量產生「存根聯」收據 PDF , 並以 ZIP 壓縮檔回應<br>
	 * 對象是所有已編列流水序號 (attendees.sequence_no 不為 NULL) 的與會者,
	 * 底版圖換成存根聯 {@link #RECEIPT_COUNTERFOIL_BG_PATH} , 其餘欄位與單張收據完全相同
	 * <p>
	 * 1. 檔名以 member.chinese_name 命名 , 同名時後面補上收據流水號 (例如 王小明_E-5606.pdf)<br>
	 * 2. 沒有中文姓名的人改用英文姓名 , 連英文姓名也沒有才用 member_{memberId}<br>
	 * 3. 沒有中文姓名、或是開立收據失敗 (例如查無已付款的註冊費訂單) 的人,
	 * 會一併記錄在 ZIP 內的「_收據開立說明.txt」, 方便學會人工核對
	 *
	 * @param response
	 * @throws IOException
	 */
	public void generateReceiptCounterfoilZip(HttpServletResponse response) throws IOException {

		// 1.拿到所有已編列流水序號的與會者 , 以及他們對應的會員資料
		List<Attendees> attendeesList = attendeesService.getAttendeesListWithSequenceNo();
		Map<Long, Member> memberMap = memberService.getMemberMapByAttendeesList(attendeesList);

		// 2.收據模板只載入一次 , 不要每個人都重新讀一遍 .jasper
		JasperReport jasperReport = this.loadReceiptTemplate();

		// 3.設定 ZIP 的回應標頭 , 中文檔名以 RFC 5987 的 filename* 傳遞 , 避免亂碼
		response.reset();
		response.setContentType("application/zip");
		response.setCharacterEncoding("UTF-8");
		String zipFileName = URLEncoder.encode("學會收據存根聯", StandardCharsets.UTF_8).replaceAll("\\+", "%20");
		response.setHeader("Content-disposition", "attachment;filename*=UTF-8''" + zipFileName + ".zip");

		// 4.逐人開立收據 , 直接寫進 ZIP 串流 , 不在記憶體裡堆整包檔案
		// 檔名重複的紀錄 , 用來判斷要不要補上流水號
		Set<String> usedFileNames = new HashSet<>();
		// 沒有中文姓名的人
		List<String> noChineseNameList = new ArrayList<>();
		// 開立失敗的人
		List<String> failedList = new ArrayList<>();
		int successCount = 0;

		try (ZipOutputStream zipOutputStream = new ZipOutputStream(response.getOutputStream(),
				StandardCharsets.UTF_8)) {

			for (Attendees attendees : attendeesList) {

				Long memberId = attendees.getMemberId();
				Member member = memberMap.get(memberId);
				String serialNo = this.toReceiptSerialNo(attendees.getSequenceNo());

				// 4-1.查無會員資料 , 收據沒有繳款人可以印 , 直接記錄跳過
				if (member == null) {
					failedList.add(String.format("%s (memberId=%s) : 查無會員資料", serialNo, memberId));
					continue;
				}

				// 4-2.沒有中文姓名的人要回報給學會 , 檔名退回英文姓名
				String chineseName = StringUtils.trimToNull(member.getChineseName());
				if (chineseName == null) {
					noChineseNameList.add(String.format("%s (memberId=%s) : %s", serialNo, memberId,
							StringUtils.defaultIfBlank(this.resolvePayerName(member), "無姓名資料")));
				}

				// 4-3.產生這個人的存根聯 PDF , 單一個人失敗不中斷整包壓縮檔
				byte[] pdfBytes;
				try {
					pdfBytes = this.toReceiptPdfBytes(jasperReport, memberId, RECEIPT_COUNTERFOIL_BG_PATH);
				} catch (Exception e) {
					log.error("會員 {} 開立存根聯收據失敗 : {}", memberId, e.getMessage());
					failedList.add(String.format("%s (memberId=%s) : %s", serialNo, memberId, e.getMessage()));
					continue;
				}

				// 4-4.寫入 ZIP
				String entryName = this.resolveReceiptFileName(member, serialNo, usedFileNames);
				zipOutputStream.putNextEntry(new ZipEntry(entryName));
				zipOutputStream.write(pdfBytes);
				zipOutputStream.closeEntry();
				successCount++;
			}

			// 5.把「沒有中文姓名」與「開立失敗」的名單一併放進壓縮檔
			this.writeReceiptSummaryEntry(zipOutputStream, attendeesList.size(), successCount, noChineseNameList,
					failedList);

			zipOutputStream.finish();
		}

		log.info("批量開立存根聯收據完成 , 應開立 {} 人 , 成功 {} 人 , 無中文姓名 {} 人 , 失敗 {} 人", attendeesList.size(), successCount,
				noChineseNameList.size(), failedList.size());
	}

	/**
	 * 載入收據的 .jasper 模板<br>
	 * 批量開立時模板只需要載入一次 , 之後每個人共用同一份 JasperReport
	 *
	 * @return
	 * @throws IOException
	 */
	private JasperReport loadReceiptTemplate() throws IOException {

		Resource resource = new ClassPathResource(RECEIPT_TEMPLATE_PATH);

		try (InputStream inputStream = resource.getInputStream()) {
			return (JasperReport) JRLoader.loadObject(inputStream);
		} catch (JRException e) {
			log.error("載入收據模板失敗 : {}", e.getMessage());
			throw new IOException("載入收據模板失敗", e);
		}
	}

	/**
	 * 產生單一會員的收據 PDF 位元組<br>
	 * 底版圖由外面決定 , 因此存根聯 / 收執聯都走這個方法
	 *
	 * @param jasperReport 已載入的收據模板
	 * @param memberId
	 * @param backgroundImagePath 底版圖的 classpath 位置
	 * @return
	 * @throws JRException
	 */
	private byte[] toReceiptPdfBytes(JasperReport jasperReport, Long memberId, String backgroundImagePath)
			throws JRException {

		Map<String, Object> parameters = this.buildReceiptParameters(memberId);
		parameters.put("BG_IMAGE", backgroundImagePath);

		JasperPrint print = JasperFillManager.fillReport(jasperReport, parameters, new JREmptyDataSource());

		return JasperExportManager.exportReportToPdf(print);
	}

	/**
	 * 收據在 ZIP 裡的檔名<br>
	 * 一律是「收據流水號_姓名.pdf」, 例如 E-5606_王小明.pdf<br>
	 * 姓名以中文姓名為主 , 沒有中文姓名退回 firstName + " " + lastName (例如 John Doe) ,
	 * 兩者都沒有才用 member_{memberId}
	 *
	 * @param member
	 * @param serialNo 收據流水號 , 例如 E-5606
	 * @param usedFileNames 已使用過的檔名
	 * @return
	 */
	private String resolveReceiptFileName(Member member, String serialNo, Set<String> usedFileNames) {

		String baseName = StringUtils.trimToNull(member.getChineseName());
		if (baseName == null) {
			// resolvePayerName 會以空格相連 firstName 與 lastName , 例如 "John Doe"
			baseName = StringUtils.trimToNull(this.resolvePayerName(member));
		}
		if (baseName == null) {
			baseName = "member_" + member.getMemberId();
		}

		baseName = this.toSafeFileName(baseName);

		// 檔名一律「流水號_姓名」, 解壓後即可依流水號排序 , 流水號本身唯一 , 同名的人不會互相覆蓋;
		// 流水號理論上不會是 null (沒有流水號的人根本不在這份名單裡) , 萬一真的沒有 , 再以 (2) (3) 區隔
		String candidate = serialNo == null ? baseName : serialNo + "_" + baseName;

		if (!usedFileNames.add(candidate + ".pdf")) {
			int index = 2;
			while (!usedFileNames.add(candidate + "(" + index + ").pdf")) {
				index++;
			}
			candidate = candidate + "(" + index + ")";
		}

		return candidate + ".pdf";
	}

	/**
	 * 檔名裡不能出現的字元一律換成底線<br>
	 * 會員姓名是自行填寫的欄位 , 可能夾帶 / \ : 等字元 , 直接當檔名會解壓失敗
	 *
	 * @param fileName
	 * @return
	 */
	private String toSafeFileName(String fileName) {
		return fileName.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", "_").trim();
	}

	/**
	 * 在 ZIP 內附一份開立說明<br>
	 * 把「沒有中文姓名」與「開立失敗」的名單寫進去 , 學會解壓後即可核對
	 *
	 * @param zipOutputStream
	 * @param totalCount
	 * @param successCount
	 * @param noChineseNameList
	 * @param failedList
	 * @throws IOException
	 */
	private void writeReceiptSummaryEntry(ZipOutputStream zipOutputStream, int totalCount, int successCount,
			List<String> noChineseNameList, List<String> failedList) throws IOException {

		StringBuilder summary = new StringBuilder();
		summary.append("學會收據 (存根聯) 批量開立說明").append(System.lineSeparator());
		summary.append("應開立人數 (attendees.sequence_no 不為 NULL) : ").append(totalCount).append(System.lineSeparator());
		summary.append("實際開立份數 : ").append(successCount).append(System.lineSeparator());
		summary.append(System.lineSeparator());

		summary.append("【沒有中文姓名 , 檔名改用英文姓名】 共 ").append(noChineseNameList.size()).append(" 人")
				.append(System.lineSeparator());
		if (noChineseNameList.isEmpty()) {
			summary.append("(無)").append(System.lineSeparator());
		} else {
			noChineseNameList.forEach(item -> summary.append(item).append(System.lineSeparator()));
		}
		summary.append(System.lineSeparator());

		summary.append("【開立失敗 , 未收錄在壓縮檔內】 共 ").append(failedList.size()).append(" 人")
				.append(System.lineSeparator());
		if (failedList.isEmpty()) {
			summary.append("(無)").append(System.lineSeparator());
		} else {
			failedList.forEach(item -> summary.append(item).append(System.lineSeparator()));
		}

		zipOutputStream.putNextEntry(new ZipEntry("_收據開立說明.txt"));
		zipOutputStream.write(summary.toString().getBytes(StandardCharsets.UTF_8));
		zipOutputStream.closeEntry();
	}

}
