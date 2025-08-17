// package webapp

// import java.nio.file.Files
// import cask.MainRoutes
// import cask.router.{RawDecorator, Result}
// import scalasql.DbApi.Txn
// import scalasql.Sc
// import scalasql.SqliteDialect._
// import upickle.default
// import org.sqlite.SQLiteDataSource
// import scalatags.Text.all._
// import scalatags.Text.tags2
// import scalasql.core.Expr


// object WebApp extends MainRoutes {
//   // 1. JDBC DataSource & Scalasql client setup
//   override def host: String = "0.0.0.0"     // listen on all IPv4 interfaces
//   override def port: Int = 9000            // change port from default 8080
//   private val tmpDb = Files.createTempDirectory("todo-cask-sqlite")
//   private val sqliteDs = new SQLiteDataSource()
//   sqliteDs.setUrl(s"jdbc:sqlite:${tmpDb.toAbsolutePath}/file.db")
//   private lazy val client = new scalasql.DbClient.DataSource(
//     sqliteDs,
//     config = new scalasql.Config {}
//   )

//   // 2. Transaction decorator ensures automatic commit/rollback
//   class transactional extends RawDecorator {
//     def wrapFunction(pctx: cask.Request, delegate: Delegate) = {
//       client.transaction { txn =>
//         val res = delegate(Map("txn" -> txn))
//         if (res.isInstanceOf[Result.Error]) txn.rollback()
//         res
//       }
//     }
//   }

//   // 3. Table definition using Scalasql
//   case class TodoRow[W[_]](id: W[Int], checked: W[Boolean], text: W[String])
//   object TodoRow extends scalasql.Table[TodoRow] {
//     override def tableName = "todo"  // fix to match actual table name
//     implicit def rw: default.ReadWriter[TodoRow[Sc]] = default.macroRW[TodoRow[Sc]]
//   }

//   // 4. Schema initialization & seed data
//   client.getAutoCommitClientConnection.updateRaw(
//     """
//     CREATE TABLE IF NOT EXISTS todo (
//       id INTEGER PRIMARY KEY AUTOINCREMENT,
//       checked BOOLEAN,
//       text TEXT
//     );
//     INSERT INTO todo (checked, text)
//       SELECT 1, 'Get started with Cask' WHERE NOT EXISTS (SELECT 1 FROM todo);
//     INSERT INTO todo (checked, text)
//       SELECT 0, 'Profit!' WHERE NOT EXISTS (SELECT 1 FROM todo);
//     """.stripMargin
//   )

//   // 5. Helper: render HTML body by querying via txn
//   def renderBody(state: String, txn: Txn) = {
//     // Fetch rows based on filter
//     val rows = state match {
//       case "all"       => txn.run(TodoRow.select)
//       case "active"    => txn.run(TodoRow.select.filter(!_.checked))
//       case "completed" => txn.run(TodoRow.select.filter(_.checked))
//     }
//     // Convert to (checked,text,index) and render exactly like original
//     val items = rows.zipWithIndex.map { case (r, idx) =>
//       (r.checked, r.text, idx)
//     }

//     div(
//       header(cls := "header", h1("todos"), input(cls := "new-todo", placeholder := "What needs to be done?", autofocus := "")),
//       tags2.section(cls := "main",
//         input(id := "toggle-all", cls := "toggle-all", `type` := "checkbox",
//           if (rows.forall(_.checked)) checked else () ),
//         label(`for` := "toggle-all", "Mark all as complete"),
//         ul(cls := "todo-list",
//           for ((checked, text, idx) <- items) yield li(
//             if (checked) cls := "completed" else (),
//             div(cls := "view",
//               // input(cls := "toggle", `type` := "checkbox", if (checked) checked else (), data("todo-index") := idx),
//               input(
//                 cls := "toggle",
//                 `type` := "checkbox",
//                 if (checked) scalatags.Text.all.checked else (),
//                 data("todo-index") := idx
//               ),
//               label(text),
//               button(cls := "destroy", data("todo-index") := idx)
//             ),
//             input(cls := "edit", value := text)
//           )
//         )
//       ),
//       footer(cls := "footer",
//         span(cls := "todo-count", strong(rows.count(!_.checked)), " items left"),
//         ul(cls := "filters",
//           li(cls := "todo-all", a(if (state == "all") cls := "selected" else (), "All")),
//           li(cls := "todo-active", a(if (state == "active") cls := "selected" else (), "Active")),
//           li(cls := "todo-completed", a(if (state == "completed") cls := "selected" else (), "Completed"))
//         ),
//         button(cls := "clear-completed", "Clear completed")
//       )
//     )
//   }

//   // 6. CRUD endpoints now use Scalasql transactions
//   @transactional
//   @cask.post("/list/:state")
//   def list(state: String)(txn: Txn) = renderBody(state, txn)

//   @transactional
//   @cask.post("/add/:state")
//   def add(state: String, request: cask.Request)(txn: Txn) = {
//     val text = request.text()
//     txn.run(
//       TodoRow.insert
//         .columns(_.checked := false, _.text := text)
//         .returning(_.id).single
//     )
//     renderBody(state, txn)
//   }

//   @transactional
//   @cask.post("/toggle/:state/:index")
//   def toggle(state: String, index: Int)(txn: Txn) = {
//     // Find ID by index ordering
//     val id = txn.run(TodoRow.select).map(_.id).apply(index)
//     txn.run(TodoRow.update(_.id === id).set(p => p.checked := !p.checked))
//     renderBody(state, txn)
//   }

//   @transactional
//   @cask.post("/delete/:state/:index")
//   def delete(state: String, index: Int)(txn: Txn) = {
//     val id = txn.run(TodoRow.select).map(_.id).apply(index)
//     txn.run(TodoRow.delete(_.id === id))
//     renderBody(state, txn)
//   }

//   @transactional
//   @cask.post("/clear-completed/:state")
//   def clearCompleted(state: String)(txn: Txn) = {
//     txn.run(TodoRow.delete(_.checked))
//     renderBody(state, txn)
//   }

//   @transactional
//   @cask.post("/toggle-all/:state")
//   def toggleAll(state: String)(txn: Txn) = {
//     val allChecked = txn.run(TodoRow.select).forall(_.checked)
//     txn.run(TodoRow.update(_ => Expr(true)).set(p => p.checked := !allChecked))
//     renderBody(state, txn)
//   }

//   // 7. Serve index.html with Webjar references
//   @cask.get("/")
//   def index() = {
//     val rendered = client.transaction(txn => renderBody("all", txn))
//     doctype("html")(
//       html(lang := "en",
//         head(
//           meta(charset := "utf-8"),
//           meta(name := "viewport", content := "width=device-width, initial-scale=1"),
//           tags2.title("Template • TodoMVC"),
//           link(rel := "stylesheet", href := "/webjars/todomvc/3.7.1/index.css")
//         ),
//         body(
//           tags2.section(cls := "todoapp", rendered),
//           footer(cls := "info",
//             p("Double-click to edit a todo"),
//             p("Created by ", a(href := "http://todomvc.com", "Li Haoyi")),
//             p("Part of ", a(href := "http://todomvc.com", "TodoMVC"))
//           ),
//           script(src := "/webjars/todomvc/3.7.1/main.js")
//         )
//       )
//     )
//   }


//   // 8. Static resources: serve Webjars
//   @cask.staticResources("/webjars")
//   def webjars() = "META-INF/resources/webjars"

//   initialize()
// }
