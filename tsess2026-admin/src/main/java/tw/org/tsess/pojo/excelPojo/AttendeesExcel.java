package tw.org.tsess.pojo.excelPojo;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import com.alibaba.excel.annotation.ExcelProperty;
import com.alibaba.excel.annotation.write.style.ColumnWidth;
import com.alibaba.excel.annotation.write.style.ContentRowHeight;

import lombok.Data;

@Data
// 每列高度為 100 pt（圖片建議 100~120pt 可完全顯示 200px 的圖）
@ContentRowHeight(100)
// 表示這一欄的寬度為「20 個字元」每個單位是約 1 個英文字的寬度，20 大致對應圖片寬度約 200px
@ColumnWidth(80 / 4)
public class AttendeesExcel {

	@ExcelProperty("參加者ID")
	private String attendeesId;

	@ExcelProperty("初次簽到時間")
	private LocalDateTime firstCheckinTime;

	@ExcelProperty("最後簽退時間")
	private LocalDateTime lastCheckoutTime;

	@ExcelProperty("會員ID")
	private String memberId;
	
	@ExcelProperty("格式化流水號")
	private String sequenceNo;
	
	@ExcelProperty("收據編號")
	private String receiptNo;

	// Member 相關欄位

	@ExcelProperty("頭銜")
	private String title;

	@ExcelProperty("名字")
	private String firstName;

	@ExcelProperty("姓氏")
	private String lastName;

	@ExcelProperty("護照號碼 OR 台灣身分證字號")
	private String idCard;

	@ExcelProperty("中文姓名")
	private String chineseName;

	@ExcelProperty("E-Mail")
	private String email;

	@ExcelProperty("單位(所屬的機構)")
	private String affiliation;

	@ExcelProperty("職稱")
	private String jobTitle;

	@ExcelProperty("國家")
	private String country;

	@ExcelProperty("匯款帳號-後五碼(台灣)")
	private String remitAccountLast5;

	@ExcelProperty("電話號碼")
	private String phone;

	// Entity中為Integer , Excel 為String 
	@ExcelProperty("會員資格")
	private String category;

	@ExcelProperty("資格的補充")
	private String categoryExtra;

	@ExcelProperty("收據抬頭統編")
	private String receipt;

	@ExcelProperty("統一編號")
	private String taxId;

	@ExcelProperty("餐食調查")
	private String food;

	@ExcelProperty("飲食禁忌")
	private String foodTaboo;

	@ExcelProperty("群組代號")
	private String groupCode;

	@ExcelProperty("主報名者(master),子報名者(slave)")
	private String groupRole;
	
	@ExcelProperty("備註")
	private String remark;

	// 訂單 相關欄位 (會員的註冊費訂單)
	// 匯入更新只認「參加者ID」與「收據編號」, 以下欄位皆為唯讀參考用, 填寫不會回寫資料庫

	@ExcelProperty("訂單ID")
	private String ordersId;

	@ExcelProperty("訂單項目")
	private String itemsSummary;

	@ExcelProperty("訂單總金額")
	private BigDecimal totalAmount;

	@ExcelProperty("付款狀態")
	private String orderStatus;

	// Payment(綠界金流) 相關欄位 , 人工確認收款(匯款)者不會有金流紀錄, 欄位會留白

	@ExcelProperty("付款方式")
	private String paymentType;

	@ExcelProperty("實際交易金額")
	private Integer tradeAmt;

	@ExcelProperty("付款日期")
	private LocalDateTime paymentDate;

	@ExcelProperty("綠界交易編號")
	private String tradeNumber;

	@ExcelProperty("特店交易編號")
	private String merchantTradeNumber;

	@ExcelProperty("交易手續費")
	private Integer paymentTypeChargeFee;

	// 實際交易金額 扣掉 交易手續費 , 也就是學會真正入帳的金額
	@ExcelProperty("實收金額")
	private Integer netReceivedAmount;

	@ExcelProperty(value = "簽到QRCode")
	private byte[] QRcodeImage;

}
